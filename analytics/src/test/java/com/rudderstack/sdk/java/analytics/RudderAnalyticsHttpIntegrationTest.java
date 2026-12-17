package com.rudderstack.sdk.java.analytics;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.singletonMap;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rudderstack.sdk.java.analytics.messages.IdentifyMessage;
import com.rudderstack.sdk.java.analytics.messages.Message;
import com.rudderstack.sdk.java.analytics.messages.TrackMessage;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import okio.Buffer;
import org.junit.After;
import org.junit.Test;

public class RudderAnalyticsHttpIntegrationTest implements Callback {
  private static final String WRITE_KEY = "loopback-write-key";
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final List<String> successes = new CopyOnWriteArrayList<>();
  private final List<String> failures = new CopyOnWriteArrayList<>();
  private final List<Throwable> errors = new CopyOnWriteArrayList<>();
  private final CountDownLatch firstRequest = new CountDownLatch(1);
  private CountDownLatch callbacks;
  private HttpServer server;
  private RudderAnalytics analytics;

  private void start(int firstStatus) throws IOException {
    start(firstStatus, 1);
  }

  private void start(int firstStatus, int expectedCallbacks) throws IOException {
    callbacks = new CountDownLatch(expectedCallbacks);
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try {
            requests.add(new Request(exchange));
            firstRequest.countDown();
            int status = requests.size() == 1 ? firstStatus : 200;
            if (status == 429 || status >= 500) {
              // Use the shortest positive Retry-After to avoid the randomized default backoff.
              exchange.getResponseHeaders().set("Retry-After", "1");
            }
            byte[] response =
                (status == 400 ? "{\"message\":\"Invalid event\"}" : "{}").getBytes(UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
          } finally {
            exchange.close();
          }
        });
    server.start();
    analytics =
        RudderAnalytics.builder(WRITE_KEY)
            .setDataPlaneUrl("http://127.0.0.1:" + server.getAddress().getPort())
            .client(Platform.get().defaultClient(true).newBuilder().proxy(Proxy.NO_PROXY).build())
            .flushQueueSize(2)
            .flushInterval(1, TimeUnit.HOURS)
            .retries(1)
            .callback(this)
            .build();
  }

  @After
  public void tearDown() {
    try {
      if (analytics != null) analytics.shutdown();
    } finally {
      if (server != null) server.stop(0);
    }
  }

  @Override
  public void success(Message message) {
    successes.add(message.messageId());
    callbacks.countDown();
  }

  @Override
  public void failure(Message message, Throwable throwable) {
    failures.add(message.messageId());
    errors.add(throwable);
    callbacks.countDown();
  }

  @Test
  public void queueThresholdUploadsAuthenticatedGzipBatch() throws Exception {
    start(200, 2);
    analytics.enqueue(
        TrackMessage.builder("Order Completed")
            .messageId("track-id")
            .userId("user-1")
            .properties(singletonMap("total", 42)));
    analytics.enqueue(
        IdentifyMessage.builder()
            .messageId("identify-id")
            .userId("user-1")
            .traits(singletonMap("plan", "pro")));
    // Observe the automatic upload before shutdown can trigger a flush.
    assertThat(firstRequest.await(10, SECONDS)).as("Queue threshold triggered upload").isTrue();
    analytics.shutdown();
    assertThat(callbacks.await(10, SECONDS)).as("Delivered batch callbacks").isTrue();

    assertThat(errors).isEmpty();
    assertThat(successes).containsExactly("track-id", "identify-id");
    assertThat(requests).hasSize(1);
    Request request = requests.get(0);
    assertThat(request.method).isEqualTo("POST");
    assertThat(request.path).isEqualTo("/v1/batch");
    assertThat(request.headers.getFirst("Content-Type")).isEqualTo("application/json");
    assertThat(request.headers.getFirst("Content-Encoding")).isEqualTo("gzip");
    assertThat(request.headers.getFirst("User-Agent"))
        .isEqualTo("analytics-java/" + AnalyticsVersion.get());
    String credentials = Base64.getEncoder().encodeToString((WRITE_KEY + ":").getBytes(UTF_8));
    assertThat(request.headers.getFirst("Authorization")).isEqualTo("Basic " + credentials);

    JsonObject body = request.json();
    assertThat(Instant.parse(body.get("sentAt").getAsString())).isAfter(Instant.EPOCH);
    JsonArray batch = body.getAsJsonArray("batch");
    assertThat(batch.size()).isEqualTo(2);
    JsonObject track = batch.get(0).getAsJsonObject();
    assertThat(track.get("messageId").getAsString()).isEqualTo("track-id");
    assertThat(track.get("type").getAsString()).isEqualTo("track");
    assertThat(track.get("userId").getAsString()).isEqualTo("user-1");
    assertThat(track.get("event").getAsString()).isEqualTo("Order Completed");
    assertThat(track.getAsJsonObject("properties").get("total").getAsInt()).isEqualTo(42);
    JsonObject identify = batch.get(1).getAsJsonObject();
    assertThat(identify.get("messageId").getAsString()).isEqualTo("identify-id");
    assertThat(identify.get("type").getAsString()).isEqualTo("identify");
    assertThat(identify.get("userId").getAsString()).isEqualTo("user-1");
    assertThat(identify.getAsJsonObject("traits").get("plan").getAsString()).isEqualTo("pro");
  }

  @Test
  public void retriesServerErrorAfterRequestedDelay() throws Exception {
    assertRetry(500);
  }

  @Test
  public void retriesRateLimitAfterRequestedDelay() throws Exception {
    assertRetry(429);
  }

  private void assertRetry(int status) throws Exception {
    start(status);
    analytics.enqueue(TrackMessage.builder("Retry").userId("user-1").messageId("retry-id"));
    analytics.flush();
    analytics.shutdown();

    assertThat(errors).isEmpty();
    assertThat(successes).containsExactly("retry-id");
    assertThat(requests).hasSize(2);
    Request first = requests.get(0);
    Request retry = requests.get(1);
    assertThat(retry.receivedNanos - first.receivedNanos).isGreaterThanOrEqualTo(SECONDS.toNanos(1));
    JsonObject body = first.json();
    JsonArray batch = body.getAsJsonArray("batch");
    assertThat(batch.size()).isEqualTo(1);
    assertThat(batch.get(0).getAsJsonObject().get("messageId").getAsString()).isEqualTo("retry-id");
    assertThat(retry.json()).isEqualTo(body);
  }

  @Test
  public void badRequestReportsFailureWithoutRetry() throws Exception {
    start(400);
    analytics.enqueue(TrackMessage.builder("Invalid").userId("user-1").messageId("bad-id"));
    analytics.flush();
    analytics.shutdown();

    assertThat(requests).hasSize(1);
    assertThat(successes).isEmpty();
    assertThat(failures).containsExactly("bad-id");
    assertThat(errors.get(0)).isInstanceOf(RudderHttpException.class);
    RudderHttpException failure = (RudderHttpException) errors.get(0);
    assertThat(failure.getKind()).isEqualTo(DeliveryException.Kind.TERMINAL);
    assertThat(failure.getAttempts()).isEqualTo(1);
    assertThat(failure.getStatusCode()).isEqualTo(400);
    assertThat(failure.getReason()).isEqualTo("Invalid event");
  }

  @Test
  public void flushUploadsPartialBatch() throws Exception {
    start(200);
    analytics.enqueue(TrackMessage.builder("Pending").userId("user-1").messageId("flush-id"));
    analytics.flush();

    assertPartialBatch("flush-id");
  }

  @Test
  public void shutdownUploadsPartialBatchWithoutExplicitFlush() throws Exception {
    start(200);
    analytics.enqueue(TrackMessage.builder("Pending").userId("user-1").messageId("shutdown-id"));
    analytics.shutdown();
    assertThat(callbacks.await(10, SECONDS)).as("Delivered shutdown callback").isTrue();

    assertPartialBatch("shutdown-id");
  }

  private void assertPartialBatch(String messageId) throws IOException {
    assertThat(errors).isEmpty();
    assertThat(successes).containsExactly(messageId);
    assertThat(requests).hasSize(1);
    JsonArray batch = requests.get(0).json().getAsJsonArray("batch");
    assertThat(batch.size()).isEqualTo(1);
    assertThat(batch.get(0).getAsJsonObject().get("messageId").getAsString()).isEqualTo(messageId);
  }

  private static class Request {
    final long receivedNanos;
    final String method;
    final String path;
    final Headers headers;
    final byte[] body;

    Request(HttpExchange exchange) throws IOException {
      method = exchange.getRequestMethod();
      path = exchange.getRequestURI().getPath();
      headers = exchange.getRequestHeaders();
      body = new Buffer().readFrom(exchange.getRequestBody()).readByteArray();
      receivedNanos = System.nanoTime();
    }

    JsonObject json() throws IOException {
      try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
        return JsonParser.parseReader(new InputStreamReader(gzip, UTF_8)).getAsJsonObject();
      }
    }
  }
}
