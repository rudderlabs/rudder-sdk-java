package com.rudderstack.sdk.java.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.Log;
import com.rudderstack.sdk.java.analytics.RudderHttpException;
import com.rudderstack.sdk.java.analytics.http.RudderService;
import com.rudderstack.sdk.java.analytics.messages.Batch;
import com.rudderstack.sdk.java.analytics.messages.Message;
import com.rudderstack.sdk.java.analytics.messages.TrackMessage;
import com.segment.backo.Backo;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.ResponseBody;
import okio.Timeout;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;

public class UploadDeadlineTest {
  private static final Backo BACKOFF = Backo.builder().base(TimeUnit.MILLISECONDS, 1).build();
  private final Message message = TrackMessage.builder("event").userId("u").build();
  private final Batch batch =
      Batch.create(Collections.emptyMap(), Collections.singletonList(message));
  private final Callback callback = mock(Callback.class);

  private AnalyticsClient client(RudderService service, ExecutorService network) {
    return AnalyticsClient.create(
        null,
        service,
        16,
        1,
        60000,
        0,
        512000,
        Log.NONE,
        Executors.defaultThreadFactory(),
        network,
        Collections.singletonList(callback));
  }

  @SuppressWarnings("unchecked")
  private Call<ResponseBody> call() {
    Call<ResponseBody> call = mock(Call.class);
    when(call.timeout()).thenReturn(new Timeout());
    return call;
  }

  @Test
  public void capturesHeadersOnSuppliedExecutorAndBoundsOutstandingCalls() throws Exception {
    ThreadLocal<Boolean> context = new ThreadLocal<>();
    ExecutorService network =
        Executors.newSingleThreadExecutor(
            r ->
                new Thread(
                    () -> {
                      context.set(true);
                      r.run();
                    }));
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger starts = new AtomicInteger();
    Call<ResponseBody> blocked = call();
    when(blocked.execute())
        .thenAnswer(
            invocation -> {
              assertThat(context.get()).isTrue();
              starts.incrementAndGet();
              AnalyticsClient.recordCapturedHttpError(429, "Too Many Requests", "30", "busy");
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return Response.success(null);
            });
    AnalyticsClient client = client((url, b) -> blocked, network);
    try {
      AnalyticsClient.TransportResult timedOut = client.executeWithDeadline(blocked, 50);
      assertThat(timedOut.captured.statusCode).isEqualTo(429);
      assertThat(timedOut.captured.retryAfterHeader).isEqualTo("30");
      assertThat(timedOut.captured.errorBody).isEqualTo("busy");
      for (int i = 0; i < 4; i++) {
        assertThat(client.executeWithDeadline(blocked, 50).failure).hasMessageContaining("busy");
      }
      verify(blocked).cancel();
      assertThat(starts.get()).isEqualTo(1);
    } finally {
      release.countDown();
      client.shutdown();
    }
  }

  @Test
  public void shutdownDrainsQueuedBatchOnSuppliedExecutor() throws Exception {
    ExecutorService network = Executors.newSingleThreadExecutor(r -> new Thread(r, "http-worker"));
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Call<ResponseBody> first = call();
    when(first.execute())
        .thenAnswer(
            invocation -> {
              entered.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return Response.success(null);
            });
    Call<ResponseBody> second = call();
    when(second.execute())
        .thenAnswer(
            invocation -> {
              assertThat(Thread.currentThread().getName()).isEqualTo("http-worker");
              return Response.success(null);
            });
    AtomicBoolean initial = new AtomicBoolean(true);
    AnalyticsClient client = client((url, b) -> initial.getAndSet(false) ? first : second, network);
    Message next = TrackMessage.builder("second").userId("u").build();
    try {
      client.enqueue(message);
      assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
      client.enqueue(next);
      client.shutdown();
      assertThat(network.isShutdown()).isFalse();
      release.countDown();
      verify(callback, timeout(3000)).success(next);
      assertThat(network.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
      client.shutdown();
    }
  }

  @Test
  public void checksForExtendedPauseBeforeSending() {
    AnalyticsClient client =
        client(
            (url, b) -> {
              throw new AssertionError("unexpected call");
            },
            Executors.newSingleThreadExecutor());
    RudderHttpException reason = new RudderHttpException(429, "Too Many Requests", "busy");
    AtomicInteger sleeps = new AtomicInteger();
    AtomicBoolean sent = new AtomicBoolean();
    try {
      client.pauseDelivery(100, reason);
      new AnalyticsClient.BatchUploadTask(client, BACKOFF, batch, 0, 3000) {
        @Override
        void sleep(long millis) throws InterruptedException {
          if (sleeps.incrementAndGet() == 1) {
            client.pauseDelivery(millis + 250, reason);
          }
          super.sleep(millis);
        }

        @Override
        boolean upload(long budget) {
          assertThat(client.remainingPauseMillis()).isZero();
          sent.set(true);
          return false;
        }
      }.run();
      assertThat(sent.get()).isTrue();
      assertThat(sleeps.get()).isGreaterThanOrEqualTo(2);
    } finally {
      client.shutdown();
    }
  }
}
