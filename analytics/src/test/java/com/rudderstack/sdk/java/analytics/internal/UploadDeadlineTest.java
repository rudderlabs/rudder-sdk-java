package com.rudderstack.sdk.java.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.DeliveryException;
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
import java.util.concurrent.Future;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.ResponseBody;
import okio.Timeout;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import retrofit2.mock.Calls;
import retrofit2.Call;
import retrofit2.Response;

public class UploadDeadlineTest {
  private static final Backo BACKOFF = Backo.builder().base(TimeUnit.MILLISECONDS, 1).build();
  private final Message message = TrackMessage.builder("event").userId("u").build();
  private final Batch batch =
      Batch.create(Collections.emptyMap(), Collections.singletonList(message));
  private final Callback callback = mock(Callback.class);

  private AnalyticsClient client(RudderService service, ExecutorService network) {
    return client(service, network, 0);
  }

  private AnalyticsClient client(RudderService service, ExecutorService network, int retries) {
    return AnalyticsClient.create(
        null,
        service,
        16,
        1,
        60000,
        retries,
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
  public void defaultTaskBoundsTheCallTimeout() throws Exception {
    Call<ResponseBody> request = call();
    when(request.execute()).thenReturn(Response.success(null));
    AnalyticsClient client = client((url, b) -> request, Executors.newCachedThreadPool());
    try {
      AnalyticsClient.BatchUploadTask task =
          AnalyticsClient.BatchUploadTask.create(client, batch, 0);
      assertThat(task).extracting("backo.base", "backo.cap").containsExactly(100L, 10000L);
      task.run();
      assertThat(request.timeout().timeoutNanos())
          .isBetween(TimeUnit.SECONDS.toNanos(44), TimeUnit.SECONDS.toNanos(45));
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void cachedPoolSendsInParallelAndFlushJoinsActiveBatches() throws Exception {
    CountDownLatch started = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    Call<ResponseBody> request = call();
    when(request.execute())
        .thenAnswer(
            invocation -> {
              started.countDown();
              assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
              return Response.success(null);
            });
    AnalyticsClient client = client((url, b) -> request, Executors.newCachedThreadPool());
    ExecutorService caller = Executors.newSingleThreadExecutor();
    try {
      client.enqueue(message);
      Message second = TrackMessage.builder("second").userId("u").build();
      client.enqueue(second);
      assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
      Future<?> flush = caller.submit(() -> client.flush(2000));
      verify(callback, after(100).never()).success(any());
      assertThat(flush.isDone()).isFalse();
      release.countDown();
      flush.get(2, TimeUnit.SECONDS);
      verify(callback).success(message);
      verify(callback).success(second);
      verify(request, times(2)).execute();
    } finally {
      release.countDown();
      caller.shutdownNow();
      client.shutdown();
    }
  }

  private Response<ResponseBody> delayed408() {
    okhttp3.Response raw =
        new okhttp3.Response.Builder()
            .request(new okhttp3.Request.Builder().url("https://example.com").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(408)
            .message("Request Timeout")
            .header("Retry-After", "1")
            .build();
    return Response.error(ResponseBody.create(null, "{\"error\":false,\"message\":\"busy\"}"), raw);
  }

  @Test
  public void flushReportsRetained408AndLaterTransportExhaustionInOrder() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    AnalyticsClient client =
        client(
            (url, b) ->
                calls.incrementAndGet() == 1
                    ? Calls.response(delayed408())
                    : Calls.failure(new java.net.SocketTimeoutException("slow")),
            Executors.newCachedThreadPool(),
            1);
    try {
      client.enqueue(message);
      client.flush(500);
      ArgumentCaptor<DeliveryException> retrying = ArgumentCaptor.forClass(DeliveryException.class);
      verify(callback).retrying(eq(message), retrying.capture());
      DeliveryException retained = retrying.getValue();
      assertThat(retained.isFinal()).isFalse();
      assertThat(retained.getKind()).isEqualTo(DeliveryException.Kind.RETRYING);
      assertThat(retained.getAttempts()).isEqualTo(1);
      assertThat(retained.getRetryReason()).isEqualTo("server-408");
      assertThat(((RudderHttpException) retained).getReason()).isEqualTo("busy");
      verify(callback, never()).failure(any(), any());
      ArgumentCaptor<Throwable> end = ArgumentCaptor.forClass(Throwable.class);
      verify(callback, timeout(3000)).failure(eq(message), end.capture());
      DeliveryException exhausted = (DeliveryException) end.getValue();
      assertThat(exhausted.isFinal()).isTrue();
      assertThat(exhausted.getKind()).isEqualTo(DeliveryException.Kind.RETRY_EXHAUSTED);
      assertThat(exhausted.getRetryReason()).isEqualTo("client-timeout");
      assertThat(exhausted.getAttempts()).isEqualTo(2);
      assertThat(exhausted.getElapsedMillis()).isGreaterThanOrEqualTo(900L);
      assertThat(exhausted).isNotInstanceOf(RudderHttpException.class);
      assertThat(calls.get()).isEqualTo(2);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void activeBatchPreventsEarlyReleaseBesideDelayedRetry() throws Exception {
    CountDownLatch active = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Call<ResponseBody> blocked = call();
    when(blocked.execute())
        .thenAnswer(
            invocation -> {
              active.countDown();
              release.await(5, TimeUnit.SECONDS);
              return Response.success(null);
            });
    Message second = TrackMessage.builder("second").userId("u").build();
    AtomicBoolean initial = new AtomicBoolean(true);
    AnalyticsClient client =
        client(
            (url, b) ->
                b.batch().contains(second)
                    ? blocked
                    : initial.getAndSet(false)
                        ? Calls.response(delayed408())
                        : Calls.response(Response.success(null)),
            Executors.newCachedThreadPool(),
            1);
    try {
      client.enqueue(message);
      client.enqueue(second);
      assertThat(active.await(2, TimeUnit.SECONDS)).isTrue();
      long start = System.nanoTime();
      java.util.Map<Integer, DeliveryException> reports = client.flush(250);
      assertThat(reports.values()).hasSize(1);
      assertThat(reports.values().iterator().next().getRetryReason()).isEqualTo("server-408");
      assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(240L, 900L);
      verify(callback, timeout(500)).retrying(eq(message), any());
      verify(callback, never()).retrying(eq(second), any());
      release.countDown();
      client.flush(2000);
      verify(callback).success(message);
      verify(callback).success(second);
      verify(callback, never()).failure(any(), any());
    } finally {
      release.countDown();
      client.shutdown();
    }
  }

  @Test
  public void queuedSendPreventsEarlyReleaseBesideDelayedRetry() {
    Message second = TrackMessage.builder("second").userId("u").build();
    AtomicBoolean initial = new AtomicBoolean(true);
    AnalyticsClient client =
        client(
            (url, b) ->
                initial.getAndSet(false)
                    ? Calls.response(delayed408())
                    : Calls.response(Response.success(null)),
            Executors.newFixedThreadPool(1),
            1);
    try {
      client.enqueue(message);
      client.enqueue(second);
      long start = System.nanoTime();
      client.flush(250);
      assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(240L, 900L);
      verify(callback, timeout(500)).retrying(eq(message), any());
      verify(callback, never()).retrying(eq(second), any());
      client.flush(2000);
      verify(callback).success(second);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void blockedRetryHookCannotExtendFlushOrOvertakeFinalSuccess() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              release.await(5, TimeUnit.SECONDS);
              return null;
            })
        .when(callback)
        .retrying(any(), any());
    CountDownLatch firstAttempt = new CountDownLatch(1);
    AtomicBoolean initial = new AtomicBoolean(true);
    AnalyticsClient client =
        client(
            (url, b) -> {
              if (initial.getAndSet(false)) {
                firstAttempt.countDown();
                return Calls.response(delayed408());
              }
              return Calls.response(Response.success(null));
            },
            Executors.newCachedThreadPool(),
            1);
    try {
      client.enqueue(message);
      assertThat(firstAttempt.await(2, TimeUnit.SECONDS)).isTrue();
      long start = System.nanoTime();
      assertThat(client.flush(300).values()).hasSize(1);
      assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(800L);
      verify(callback, after(1000).never()).success(any());
      release.countDown();
      verify(callback, timeout(1000)).success(message);
    } finally {
      release.countDown();
      client.shutdown();
    }
  }

  @Test
  public void zeroRetryBatchDoesNotPublishPendingFailureBeforeExhaustion() throws Exception {
    CountDownLatch firstAttempt = new CountDownLatch(1);
    AnalyticsClient client =
        client(
            (url, b) -> {
              firstAttempt.countDown();
              return Calls.response(delayed408());
            },
            Executors.newCachedThreadPool(),
            0);
    try {
      client.enqueue(message);
      assertThat(firstAttempt.await(2, TimeUnit.SECONDS)).isTrue();
      assertThat(client.flush(1000)).isEmpty();
      verify(callback, never()).retrying(any(), any());
      ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
      verify(callback, timeout(1000)).failure(eq(message), failure.capture());
      assertThat(((DeliveryException) failure.getValue()).getKind())
          .isEqualTo(DeliveryException.Kind.RETRY_EXHAUSTED);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void backgroundAttemptUsesTheOriginalElapsedDeadline() {
    AnalyticsClient client =
        client((url, b) -> Calls.response(delayed408()), Executors.newCachedThreadPool());
    try {
      // The first one-second Retry-After fits. The second cannot fit in the original 1.8 s.
      new AnalyticsClient.BatchUploadTask(client, BACKOFF, batch, 5, 200, 1800).run();
      ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
      verify(callback, timeout(3000)).failure(eq(message), failure.capture());
      RudderHttpException report = (RudderHttpException) failure.getValue();
      assertThat(report.getKind()).isEqualTo(DeliveryException.Kind.RETRY_EXHAUSTED);
      assertThat(report.getAttempts()).isEqualTo(2);
      assertThat(report.getStatusCode()).isEqualTo(408);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void discardedTransportsReleaseTheirSlotAndNeverRunLate() throws Exception {
    for (RejectedExecutionHandler policy :
        new RejectedExecutionHandler[] {
          new ThreadPoolExecutor.DiscardPolicy(), new ThreadPoolExecutor.DiscardOldestPolicy()
        }) {
      ThreadPoolExecutor network =
          new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), policy);
      CountDownLatch occupied = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      network.submit(
          () -> {
            occupied.countDown();
            release.await();
            return null;
          });
      assertThat(occupied.await(2, TimeUnit.SECONDS)).isTrue();
      network.execute(() -> {});
      Call<ResponseBody> discarded = call();
      Call<ResponseBody> next = call();
      when(next.execute()).thenReturn(Response.success(null));
      AnalyticsClient client = client((url, b) -> next, network);
      try {
        assertThat(client.executeWithDeadline(discarded, 50).failure).isNotNull();
        release.countDown();
        // Wait for the worker and any retired task to drain.
        CountDownLatch drained = new CountDownLatch(1);
        assertThat(network.getQueue().offer(drained::countDown, 2, TimeUnit.SECONDS)).isTrue();
        assertThat(drained.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(client.executeWithDeadline(next, 1000).response.isSuccessful()).isTrue();
        verify(discarded, never()).execute();
      } finally {
        release.countDown();
        client.shutdown();
      }
    }
  }

  @Test
  public void capturesHeadersOnSuppliedExecutorAndBoundsOutstandingCalls() throws Exception {
    ThreadLocal<Boolean> context = new ThreadLocal<>();
    ExecutorService network =
        Executors.newFixedThreadPool(
            1,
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
  public void checksForExtendedPauseBeforeSending() throws Exception {
    AnalyticsClient client =
        spy(
            client(
                (url, b) -> Calls.response(Response.success(null)),
                Executors.newSingleThreadExecutor()));
    try {
      // The first wake sees an extension. The second wake sees that the pause has expired.
      doReturn(100L, 250L, 0L).when(client).remainingPauseMillis();
      AnalyticsClient.BatchUploadTask task =
          spy(AnalyticsClient.BatchUploadTask.create(client, batch, 0));
      doNothing().when(task).sleep(anyLong());

      task.run();

      InOrder order = inOrder(client, task);
      order.verify(client).remainingPauseMillis();
      order.verify(task).sleep(100L);
      order.verify(client).remainingPauseMillis();
      order.verify(task).sleep(250L);
      order.verify(client).remainingPauseMillis();
      order.verify(task).upload(anyLong());
      verify(callback).success(message);
    } finally {
      client.shutdown();
    }
  }
}
