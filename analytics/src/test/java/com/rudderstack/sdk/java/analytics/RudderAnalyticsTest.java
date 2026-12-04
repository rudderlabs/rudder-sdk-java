package com.rudderstack.sdk.java.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.MockitoAnnotations.initMocks;

import com.rudderstack.sdk.java.analytics.TestUtils.MessageBuilderTest;
import com.rudderstack.sdk.java.analytics.internal.AnalyticsClient;
import com.rudderstack.sdk.java.analytics.messages.Message;
import com.rudderstack.sdk.java.analytics.messages.MessageBuilder;
import com.rudderstack.sdk.java.analytics.messages.TrackMessage;
import com.squareup.burst.BurstJUnit4;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;

@RunWith(BurstJUnit4.class)
public class RudderAnalyticsTest {
  @Mock AnalyticsClient client;
  @Mock Log log;
  @Mock MessageTransformer messageTransformer;
  @Mock MessageInterceptor messageInterceptor;
  RudderAnalytics analytics;

  @Before
  public void setUp() {
    initMocks(this);

    analytics =
        new RudderAnalytics(
            client,
            Collections.singletonList(messageTransformer),
            Collections.singletonList(messageInterceptor),
            log);
  }

  @Test
  public void enqueueIsDispatched(TestUtils.MessageBuilderTest builder) {
    MessageBuilder messageBuilder = builder.get().userId("prateek");
    Message message = messageBuilder.build();
    when(messageTransformer.transform(messageBuilder)).thenReturn(true);
    when(messageInterceptor.intercept(any(Message.class))).thenReturn(message);

    analytics.enqueue(messageBuilder);

    verify(messageTransformer).transform(messageBuilder);
    verify(messageInterceptor).intercept(any(Message.class));
    verify(client).enqueue(message);
  }

  @Test
  public void doesNotEnqueueWhenTransformerReturnsFalse(TestUtils.MessageBuilderTest builder) {
    MessageBuilder messageBuilder = builder.get().userId("prateek");
    when(messageTransformer.transform(messageBuilder)).thenReturn(false);

    analytics.enqueue(messageBuilder);

    verify(messageTransformer).transform(messageBuilder);
    verify(messageInterceptor, never()).intercept(any(Message.class));
    verify(client, never()).enqueue(any(Message.class));
  }

  @Test
  public void doesNotEnqueueWhenInterceptorReturnsNull(TestUtils.MessageBuilderTest builder) {
    MessageBuilder messageBuilder = builder.get().userId("prateek");
    when(messageTransformer.transform(messageBuilder)).thenReturn(true);

    analytics.enqueue(messageBuilder);

    verify(messageTransformer).transform(messageBuilder);
    verify(messageInterceptor).intercept(any(Message.class));
    verify(client, never()).enqueue(any(Message.class));
  }

  @Test
  public void shutdownIsDispatched() {
    analytics.shutdown();

    verify(client).shutdown();
  }

  @Test
  public void flushIsDispatched() {
    analytics.flush();

    verify(client).flush();
  }

  @Test
  public void offerIsDispatched(MessageBuilderTest builder) {
    MessageBuilder messageBuilder = builder.get().userId("dummy");
    Message message = messageBuilder.build();
    when(messageTransformer.transform(messageBuilder)).thenReturn(true);
    when(messageInterceptor.intercept(any(Message.class))).thenReturn(message);

    analytics.offer(messageBuilder);

    verify(messageTransformer).transform(messageBuilder);
    verify(messageInterceptor).intercept(any(Message.class));
    verify(client).offer(message);
  }

  @Test
  public void threadSafeTest(MessageBuilderTest builder)
      throws NoSuchFieldException, IllegalAccessException, InterruptedException {
    // we want to test if msgs get lost during a multithreaded env
    RudderAnalytics analytics =
        RudderAnalytics.builder("testWriteKeyForIssue321")
            .setDataPlaneUrl("https://dataplane.example.com")
            .build();
    // So we just want to spy on the client of an Analytics  object created normally
    Field clientField = analytics.getClass().getDeclaredField("client");
    clientField.setAccessible(true);
    AnalyticsClient spy = spy((AnalyticsClient) clientField.get(analytics));
    clientField.set(analytics, spy);

    // we are going to run this test for a specific amount of seconds
    int millisRunning = 200;
    LocalDateTime initialTime = LocalDateTime.now();
    LocalDateTime now;

    // and a set number of threads will be using the library
    ExecutorService service = Executors.newFixedThreadPool(20);
    AtomicInteger counter = new AtomicInteger();

    MessageBuilder messageBuilder = builder.get().userId("jorgen25");

    do {
      service.submit(
          () -> {
            analytics.enqueue(messageBuilder);
            counter.incrementAndGet();
          });
      now = LocalDateTime.now();
    } while (initialTime.until(now, ChronoUnit.MILLIS) < millisRunning);

    service.shutdown();
    while (!service.isShutdown() || !service.isTerminated()) {}

    verify(spy, times(counter.get())).enqueue(any(Message.class));
  }

  @Test(timeout = 5000)
  public void publicFlushHandsOffLongRetryAndShutdownReportsFinalFailureOnCaller() {
    okhttp3.OkHttpClient http =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain ->
                    new okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(408)
                        .message("Request Timeout")
                        .header("Retry-After", "90")
                        .body(okhttp3.ResponseBody.create(null, "still busy"))
                        .build())
            .build();
    AtomicReference<DeliveryException> retrying = new AtomicReference<>();
    AtomicReference<DeliveryException> end = new AtomicReference<>();
    AtomicReference<Thread> endThread = new AtomicReference<>();
    Callback callback =
        new Callback() {
          @Override
          public void retrying(Message m, DeliveryException e) {
            retrying.set(e);
          }

          @Override
          public void failure(Message m, Throwable e) {
            end.set((DeliveryException) e);
            endThread.set(Thread.currentThread());
          }

          @Override
          public void success(Message m) {
            throw new AssertionError("Unexpected success");
          }
        };
    RudderAnalytics client =
        RudderAnalytics.builder("key")
            .setDataPlaneUrl("https://example.com")
            .client(http)
            .callback(callback)
            .build();
    try {
      client.enqueue(TrackMessage.builder("event").userId("u"));
      assertThat(client.flushWithReport().values()).containsExactly(retrying.get());
      assertThat(retrying.get().isFinal()).isFalse();
      assertThat(end.get()).isNull();
    } finally {
      client.shutdown();
    }
    assertThat(end.get().isFinal()).isTrue();
    assertThat(end.get().getAttempts()).isEqualTo(1);
    assertThat(endThread.get()).isSameAs(Thread.currentThread());
  }

  @Test
  public void countsEveryHttp408AndCapsDiagnosticsAt64KiB() throws Exception {
    byte[] body = new byte[70 * 1024];
    java.util.Arrays.fill(body, (byte) 'x');
    com.sun.net.httpserver.HttpServer server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    AtomicInteger requests = new AtomicInteger();
    server.createContext(
        "/v1/batch",
        exchange -> {
          requests.incrementAndGet();
          exchange.sendResponseHeaders(408, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          } finally {
            exchange.close();
          }
        });
    server.start();
    Callback callback = org.mockito.Mockito.mock(Callback.class);
    RudderAnalytics analytics =
        RudderAnalytics.builder("key")
            .setDataPlaneUrl("http://127.0.0.1:" + server.getAddress().getPort())
            .retries(1)
            .callback(callback)
            .build();
    try {
      analytics.enqueue(TrackMessage.builder("event").userId("u"));
      analytics.flush();
      org.mockito.ArgumentCaptor<Throwable> error =
          org.mockito.ArgumentCaptor.forClass(Throwable.class);
      verify(callback).failure(any(), error.capture());
      RudderHttpException failure = (RudderHttpException) error.getValue();
      assertThat(failure.getAttempts()).isEqualTo(2);
      assertThat(failure.getReason())
          .isEqualTo(new String(body, 0, 64 * 1024, StandardCharsets.UTF_8));
      assertThat(requests.get()).isEqualTo(2);
    } finally {
      analytics.shutdown();
      server.stop(0);
    }
  }

  @Test
  public void stalled401ResponseBodyPreservesStatusAndDoesNotRetry() throws Exception {
    AtomicInteger requestCount = new AtomicInteger();
    CountDownLatch releaseServer = new CountDownLatch(1);
    ServerSocket serverSocket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    ExecutorService serverExecutor = Executors.newCachedThreadPool();
    serverExecutor.submit(
        () -> {
          while (!serverSocket.isClosed()) {
            try {
              Socket socket = serverSocket.accept();
              requestCount.incrementAndGet();
              serverExecutor.submit(
                  () -> {
                    try (Socket clientSocket = socket) {
                      BufferedReader reader =
                          new BufferedReader(
                              new InputStreamReader(
                                  clientSocket.getInputStream(), StandardCharsets.UTF_8));
                      int contentLength = 0;
                      String line;
                      while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        if (line.toLowerCase().startsWith("content-length:")) {
                          contentLength = Integer.parseInt(line.substring(15).trim());
                        }
                      }
                      char[] bodyBuf = new char[contentLength];
                      int totalRead = 0;
                      while (totalRead < contentLength) {
                        int n = reader.read(bodyBuf, totalRead, contentLength - totalRead);
                        if (n == -1) break;
                        totalRead += n;
                      }
                      OutputStream out = clientSocket.getOutputStream();
                      String partial = "{\"error\":\"invalid write key\"}";
                      String responseHead =
                          "HTTP/1.1 401 Unauthorized\r\n"
                              + "Content-Type: application/json\r\n"
                              + "Content-Length: 500\r\n"
                              + "Connection: close\r\n\r\n"
                              + partial;
                      out.write(responseHead.getBytes(StandardCharsets.UTF_8));
                      out.flush();
                      releaseServer.await(5, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                      // Socket closed when client times out or test finishes.
                    }
                  });
            } catch (IOException ignored) {
              break;
            }
          }
        });

    CountDownLatch callbackLatch = new CountDownLatch(1);
    AtomicReference<Throwable> failureRef = new AtomicReference<>();
    OkHttpClient shortCallClient =
        new OkHttpClient.Builder().callTimeout(400, TimeUnit.MILLISECONDS).build();

    RudderAnalytics realAnalytics =
        RudderAnalytics.builder("write-key")
            .setDataPlaneUrl("http://127.0.0.1:" + serverSocket.getLocalPort())
            .client(shortCallClient)
            .retries(1)
            .flushQueueSize(1)
            .callback(
                new Callback() {
                  @Override
                  public void success(Message message) {
                    callbackLatch.countDown();
                  }

                  @Override
                  public void failure(Message message, Throwable throwable) {
                    failureRef.set(throwable);
                    callbackLatch.countDown();
                  }
                })
            .build();
    try {
      realAnalytics.enqueue(TrackMessage.builder("Stalled 401").userId("user-1"));
      assertThat(callbackLatch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(requestCount.get()).isEqualTo(1);
      assertThat(failureRef.get()).isInstanceOf(RudderHttpException.class);
      RudderHttpException httpError = (RudderHttpException) failureRef.get();
      assertThat(httpError.getStatusCode()).isEqualTo(401);
      assertThat(httpError.getStatusText()).isEqualTo("Unauthorized");
      assertThat(httpError.getReason()).isEqualTo("invalid write key");
    } finally {
      releaseServer.countDown();
      realAnalytics.shutdown();
      serverSocket.close();
      serverExecutor.shutdownNow();
    }
  }

  @Test
  public void transportFailureAfterEarlier401ExchangeIsRetried() throws Exception {
    AtomicInteger connections = new AtomicInteger();
    ServerSocket serverSocket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    ExecutorService serverExecutor = Executors.newCachedThreadPool();
    serverExecutor.submit(
        () -> {
          while (!serverSocket.isClosed()) {
            try {
              Socket socket = serverSocket.accept();
              int connection = connections.incrementAndGet();
              serverExecutor.submit(
                  () -> {
                    try (Socket clientSocket = socket) {
                      readRequest(clientSocket);
                      if (connection == 2) {
                        // Close the connection before sending response headers.
                        return;
                      }
                      String response =
                          connection == 1
                              ? "HTTP/1.1 401 Unauthorized\r\n"
                                  + "Content-Type: application/json\r\n"
                                  + "Content-Length: 29\r\n"
                                  + "Connection: close\r\n\r\n"
                                  + "{\"error\":\"invalid write key\"}"
                              : "HTTP/1.1 200 OK\r\n"
                                  + "Content-Length: 2\r\n"
                                  + "Connection: close\r\n\r\n"
                                  + "OK";
                      OutputStream out = clientSocket.getOutputStream();
                      out.write(response.getBytes(StandardCharsets.UTF_8));
                      out.flush();
                    } catch (Exception ignored) {
                      // Socket closed by the client or the test.
                    }
                  });
            } catch (IOException ignored) {
              break;
            }
          }
        });

    // A custom interceptor that answers a 401 with one follow-up request.
    OkHttpClient followUpClient =
        new OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .addInterceptor(
                chain -> {
                  okhttp3.Response first = chain.proceed(chain.request());
                  if (first.code() != 401) {
                    return first;
                  }
                  first.close();
                  return chain.proceed(chain.request());
                })
            .build();

    CountDownLatch callbackLatch = new CountDownLatch(1);
    AtomicReference<Throwable> failureRef = new AtomicReference<>();
    AtomicInteger successes = new AtomicInteger();
    RudderAnalytics realAnalytics =
        RudderAnalytics.builder("write-key")
            .setDataPlaneUrl("http://127.0.0.1:" + serverSocket.getLocalPort())
            .client(followUpClient)
            .retries(1)
            .flushQueueSize(1)
            .callback(
                new Callback() {
                  @Override
                  public void success(Message message) {
                    successes.incrementAndGet();
                    callbackLatch.countDown();
                  }

                  @Override
                  public void failure(Message message, Throwable throwable) {
                    failureRef.set(throwable);
                    callbackLatch.countDown();
                  }
                })
            .build();
    try {
      realAnalytics.enqueue(TrackMessage.builder("Follow-up").userId("user-1"));
      assertThat(callbackLatch.await(10, TimeUnit.SECONDS)).isTrue();
      // The follow-up exchange failed without an HTTP status, so the SDK retried the batch.
      assertThat(failureRef.get()).isNull();
      assertThat(successes.get()).isEqualTo(1);
      assertThat(connections.get()).isEqualTo(3);
    } finally {
      realAnalytics.shutdown();
      serverSocket.close();
      serverExecutor.shutdownNow();
    }
  }

  private static void readRequest(Socket socket) throws IOException {
    BufferedReader reader =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    int contentLength = 0;
    String line;
    while ((line = reader.readLine()) != null && !line.isEmpty()) {
      if (line.toLowerCase().startsWith("content-length:")) {
        contentLength = Integer.parseInt(line.substring(15).trim());
      }
    }
    char[] body = new char[contentLength];
    int totalRead = 0;
    while (totalRead < contentLength) {
      int n = reader.read(body, totalRead, contentLength - totalRead);
      if (n == -1) {
        break;
      }
      totalRead += n;
    }
  }
}
