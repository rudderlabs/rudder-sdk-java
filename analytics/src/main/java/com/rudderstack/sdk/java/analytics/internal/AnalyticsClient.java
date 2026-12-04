package com.rudderstack.sdk.java.analytics.internal;

import static com.rudderstack.sdk.java.analytics.Log.Level.DEBUG;
import static com.rudderstack.sdk.java.analytics.Log.Level.ERROR;
import static com.rudderstack.sdk.java.analytics.Log.Level.VERBOSE;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.rudderstack.sdk.java.analytics.AnalyticsVersion;
import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.Log;
import com.rudderstack.sdk.java.analytics.RudderHttpException;
import com.rudderstack.sdk.java.analytics.http.RudderService;
import com.rudderstack.sdk.java.analytics.messages.Batch;
import com.rudderstack.sdk.java.analytics.messages.Message;
import com.segment.backo.Backo;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.HttpUrl;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Response;

public class AnalyticsClient {
  private static final Map<String, ?> CONTEXT;
  private static final int BATCH_MAX_SIZE = 1024 * 500;
  private static final int MSG_MAX_SIZE = 1024 * 32;
  private static final Charset ENCODING = StandardCharsets.UTF_8;
  private static Gson gsonInstance;
  private static final int LOOPER_COMPLETION_TIMEOUT_SECONDS = 5;

  static {
    Map<String, String> library = new LinkedHashMap<>();
    library.put("name", "analytics-java");
    library.put("version", AnalyticsVersion.get());
    Map<String, Object> context = new LinkedHashMap<>();
    context.put("library", Collections.unmodifiableMap(library));
    CONTEXT = Collections.unmodifiableMap(context);
  }

  private final BlockingQueue<Message> messageQueue;
  private final HttpUrl uploadUrl;
  private final RudderService service;
  private final int size;
  private final int maximumRetries;
  private final int maximumQueueByteSize;
  private int currentQueueSizeInBytes;
  private final Log log;
  private final List<Callback> callbacks;
  private final ExecutorService networkExecutor;
  private final ExecutorService looperExecutor;
  private final ScheduledExecutorService flushScheduler;
  private final AtomicBoolean isShutDown;
  private final Future<?> looperFuture;
  private final Set<PendingRetry> pendingRetries = ConcurrentHashMap.newKeySet();
  private final ExecutorService batchExecutor;
  private final Semaphore transportSlots;
  private final AtomicReference<DeliveryPause> deliveryPause = new AtomicReference<>();

  /**
   * Extra time an upload task waits after its deadline for the canceled call to report its own
   * result. OkHttp cancels the call at the deadline, so this wait normally ends at once.
   */
  static final long TRANSPORT_CANCEL_GRACE_MILLIS = 1000L;

  /**
   * A {@code Retry-After} pause. One client sends to one data plane URL with one write key, so the
   * pause applies to every batch of this client.
   */
  private static final class DeliveryPause {
    final long untilNanos;
    final RudderHttpException cause;

    DeliveryPause(long untilNanos, RudderHttpException cause) {
      this.untilNanos = untilNanos;
      this.cause = cause;
    }
  }

  private static final class PendingRetry {
    final Batch batch;
    final Exception lastFailure;
    final AtomicBoolean claimed = new AtomicBoolean(false);

    PendingRetry(Batch batch, Exception lastFailure) {
      this.batch = batch;
      this.lastFailure = lastFailure;
    }
  }

  public static AnalyticsClient create(
      HttpUrl uploadUrl,
      RudderService rudderService,
      int queueCapacity,
      int flushQueueSize,
      long flushIntervalInMillis,
      int maximumRetries,
      int maximumQueueSizeInBytes,
      Log log,
      ThreadFactory threadFactory,
      ExecutorService networkExecutor,
      List<Callback> callbacks) {
    return new AnalyticsClient(
        new LinkedBlockingQueue<Message>(queueCapacity),
        uploadUrl,
        rudderService,
        flushQueueSize,
        flushIntervalInMillis,
        maximumRetries,
        maximumQueueSizeInBytes,
        log,
        threadFactory,
        newBatchExecutor(threadFactory, networkExecutor),
        networkExecutor,
        callbacks,
        new AtomicBoolean(false));
  }

  // Keep the HTTP executor available while queued batches drain, including after shutdown returns.
  private static ExecutorService newBatchExecutor(
      ThreadFactory threads, final ExecutorService network) {
    int workers =
        network instanceof ThreadPoolExecutor
            ? Math.max(1, ((ThreadPoolExecutor) network).getCorePoolSize())
            : 1;
    return new ThreadPoolExecutor(
        workers, workers, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>(), threads) {
      @Override
      protected void terminated() {
        network.shutdown();
      }
    };
  }

  AnalyticsClient(
      BlockingQueue<Message> messageQueue,
      HttpUrl uploadUrl,
      RudderService service,
      int maxQueueSize,
      long flushIntervalInMillis,
      int maximumRetries,
      int maximumQueueSizeInBytes,
      Log log,
      ThreadFactory threadFactory,
      ExecutorService batchExecutor,
      ExecutorService networkExecutor,
      List<Callback> callbacks,
      AtomicBoolean isShutDown) {
    this.messageQueue = messageQueue;
    this.uploadUrl = uploadUrl;
    this.service = service;
    this.size = maxQueueSize;
    this.maximumRetries = maximumRetries;
    this.maximumQueueByteSize = maximumQueueSizeInBytes;
    this.log = log;
    this.callbacks = callbacks;
    this.looperExecutor = Executors.newSingleThreadExecutor(threadFactory);
    this.networkExecutor = networkExecutor;
    this.isShutDown = isShutDown;

    this.currentQueueSizeInBytes = 0;
    this.batchExecutor = batchExecutor;
    // Do not keep submitting to an executor whose threads are stuck in canceled calls.
    // An unbounded pool uses its core size, with a minimum of two slots.
    int slots = 1;
    if (networkExecutor instanceof ThreadPoolExecutor) {
      ThreadPoolExecutor pool = (ThreadPoolExecutor) networkExecutor;
      slots =
          pool.getMaximumPoolSize() == Integer.MAX_VALUE
              ? Math.max(2, pool.getCorePoolSize())
              : pool.getMaximumPoolSize();
    }
    this.transportSlots = new Semaphore(slots);

    looperFuture = isShutDown.get() ? null : looperExecutor.submit(new Looper());

    flushScheduler = Executors.newScheduledThreadPool(1, threadFactory);
    flushScheduler.scheduleAtFixedRate(
        new Runnable() {
          @Override
          public void run() {
            flush();
          }
        },
        flushIntervalInMillis,
        flushIntervalInMillis,
        TimeUnit.MILLISECONDS);
    // log the version
    log.print(DEBUG, AnalyticsVersion.get());
  }

  /**
   * Creating GSON object everytime we check the size seems costly, create one static instance
   *
   * @return static gson instance
   */
  public static Gson getGsonInstance() {
    if (gsonInstance == null) {
      gsonInstance = new Gson();
    }
    return gsonInstance;
  }

  public int messageSizeInBytes(Message message) {
    Gson gson = getGsonInstance();
    String stringifiedMessage = gson.toJson(message);

    int sizeInBytes = stringifiedMessage.getBytes(ENCODING).length;
    return sizeInBytes;
  }

  private Boolean isBackPressuredAfterSize(int incomingSize) {
    int POISON_BYTE_SIZE = messageSizeInBytes(FlushMessage.POISON);
    int sizeAfterAdd = this.currentQueueSizeInBytes + incomingSize + POISON_BYTE_SIZE;
    return sizeAfterAdd >= Math.min(this.maximumQueueByteSize, BATCH_MAX_SIZE);
  }

  public boolean offer(Message message) {
    return messageQueue.offer(message);
  }

  public void enqueue(Message message) {
    if (message != StopMessage.STOP && isShutDown.get()) {
      log.print(ERROR, "Attempt to enqueue a message when shutdown has been called %s.", message);
      return;
    }

    try {
      // @jorgen25 message here could be regular msg, POISON or STOP. Only do regular logic if its
      // valid message
      if (message != StopMessage.STOP && message != FlushMessage.POISON) {
        int messageByteSize = messageSizeInBytes(message);

        // @jorgen25 check if message is below 32kb limit for individual messages, no need to check
        // for extra characters
        if (messageByteSize <= MSG_MAX_SIZE) {
          //          messageQueue.put(message);

          if (isBackPressuredAfterSize(messageByteSize)) {
            this.currentQueueSizeInBytes = messageByteSize;
            messageQueue.put(FlushMessage.POISON);
            messageQueue.put(message);

            log.print(VERBOSE, "Maximum storage size has been hit Flushing...");
          } else {
            messageQueue.put(message);
            this.currentQueueSizeInBytes += messageByteSize;
          }
        } else {
          log.print(
              ERROR, "Message was above individual limit. MessageId: %s", message.messageId());
          notifyOversizedMessage(message);
        }
      } else {
        messageQueue.put(message);
      }
    } catch (InterruptedException e) {
      log.print(ERROR, e, "Interrupted while adding message %s.", message);
      Thread.currentThread().interrupt();
    }
  }

  private void notifyOversizedMessage(Message message) {
    IllegalArgumentException failure =
        new IllegalArgumentException("Message exceeds " + MSG_MAX_SIZE + " bytes");
    for (Callback callback : callbacks) {
      try {
        callback.failure(message, failure);
      } catch (RuntimeException exception) {
        log.print(ERROR, exception, "Failure callback threw for message %s.", message.messageId());
      }
    }
  }

  public void flush() {
    if (!isShutDown.get()) {
      enqueue(FlushMessage.POISON);
    }
  }

  public void shutdown() {
    if (isShutDown.compareAndSet(false, true)) {
      final long start = System.currentTimeMillis();

      // first let's tell the system to stop
      enqueue(StopMessage.STOP);

      // we can shutdown the flush scheduler without worrying
      flushScheduler.shutdownNow();
      failPendingRetries();

      waitForLooperCompletion();
      shutdownAndWait(looperExecutor, "looper");
      shutdownAndWait(batchExecutor, "batch");

      log.print(
          VERBOSE, "Analytics client shut down in %s ms", (System.currentTimeMillis() - start));
    }
  }

  private static final ThreadLocal<AtomicReference<CapturedHttpError>> ACTIVE_CAPTURE =
      new ThreadLocal<>();

  /** Internal capture of non-2xx HTTP metadata before error body buffering can time out. */
  public static final class CapturedHttpError {
    final int statusCode;
    final String statusMessage;
    final String retryAfterHeader;
    final String errorBody;

    CapturedHttpError(
        int statusCode, String statusMessage, String retryAfterHeader, String errorBody) {
      this.statusCode = statusCode;
      this.statusMessage = statusMessage;
      this.retryAfterHeader = retryAfterHeader;
      this.errorBody = errorBody;
    }
  }

  public static void recordCapturedHttpError(
      int statusCode, String statusMessage, String retryAfterHeader, String errorBody) {
    AtomicReference<CapturedHttpError> capture = ACTIVE_CAPTURE.get();
    if (capture != null) {
      capture.set(new CapturedHttpError(statusCode, statusMessage, retryAfterHeader, errorBody));
    }
  }

  /** Clear metadata from the previous exchange before a redirect or authentication follow-up. */
  public static void clearCapturedHttpError() {
    AtomicReference<CapturedHttpError> capture = ACTIVE_CAPTURE.get();
    if (capture != null) {
      capture.set(null);
    }
  }

  /** The result of one HTTP call: a response, or a transport failure with captured metadata. */
  static final class TransportResult {
    final Response<ResponseBody> response;
    final IOException failure;
    final CapturedHttpError captured;

    private TransportResult(
        Response<ResponseBody> response, IOException failure, CapturedHttpError captured) {
      this.response = response;
      this.failure = failure;
      this.captured = captured;
    }

    static TransportResult of(Response<ResponseBody> response) {
      return new TransportResult(response, null, null);
    }

    static TransportResult failed(IOException failure, CapturedHttpError captured) {
      return new TransportResult(null, failure, captured);
    }

    void discard() {
      if (response == null) {
        return;
      }
      closeQuietly(response.body());
      closeQuietly(response.errorBody());
    }

    private static void closeQuietly(ResponseBody body) {
      if (body == null) {
        return;
      }
      try {
        body.close();
      } catch (RuntimeException ignored) {
        // The result is discarded.
      }
    }
  }

  static TransportResult executeCall(
      Call<ResponseBody> call, AtomicReference<CapturedHttpError> capture) {
    ACTIVE_CAPTURE.set(capture);
    try {
      return TransportResult.of(call.execute());
    } catch (IOException error) {
      return TransportResult.failed(error, capture.get());
    } finally {
      ACTIVE_CAPTURE.remove();
    }
  }

  /**
   * Runs {@code call} on a transport thread and waits at most {@code budgetMillis} plus a short
   * grace period. OkHttp cannot cancel some blocking steps, such as a DNS lookup. In that case the
   * upload task stops waiting, takes ownership of the outcome, and reports a timeout. The late
   * result of the call is then discarded, so only one task reports the outcome.
   */
  TransportResult executeWithDeadline(final Call<ResponseBody> call, long budgetMillis)
      throws Exception {
    final AtomicBoolean claimed = new AtomicBoolean(false);
    final AtomicReference<CapturedHttpError> capture = new AtomicReference<>();
    if (!transportSlots.tryAcquire()) {
      return TransportResult.failed(
          new IOException("HTTP executor is busy with earlier uploads"), null);
    }
    Future<TransportResult> future;
    try {
      future =
          networkExecutor.submit(
              () -> {
                try {
                  if (!claimed.get()) {
                    TransportResult result = executeCall(call, capture);
                    if (claimed.compareAndSet(false, true)) {
                      return result;
                    }
                    result.discard();
                  }
                  return null;
                } finally {
                  transportSlots.release();
                }
              });
    } catch (RuntimeException rejected) {
      transportSlots.release();
      if (!(rejected instanceof RejectedExecutionException)) {
        throw rejected;
      }
      return TransportResult.failed(
          new IOException("HTTP executor rejected the upload", rejected), null);
    }

    boolean interrupted = false;
    try {
      try {
        return future.get(budgetMillis + TRANSPORT_CANCEL_GRACE_MILLIS, TimeUnit.MILLISECONDS);
      } catch (TimeoutException timedOut) {
        // Fall through and take ownership of the outcome.
      } catch (InterruptedException interruptedWait) {
        interrupted = true;
      }
      call.cancel();
      if (claimed.compareAndSet(false, true)) {
        return TransportResult.failed(
            new InterruptedIOException(
                interrupted
                    ? "Upload interrupted"
                    : "Upload did not complete before the retry cycle deadline"),
            capture.get());
      }
      // The call finished first. Its result is ready.
      while (true) {
        try {
          return future.get();
        } catch (InterruptedException interruptedWait) {
          interrupted = true;
        }
      }
    } catch (ExecutionException failed) {
      Throwable cause = failed.getCause();
      if (cause instanceof Exception) {
        throw (Exception) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw failed;
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /** Pauses delivery of every batch of this client after a {@code 429}. */
  void pauseDelivery(long delayMillis, RudderHttpException cause) {
    if (delayMillis <= 0) {
      return;
    }
    DeliveryPause next =
        new DeliveryPause(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMillis), cause);
    while (true) {
      DeliveryPause current = deliveryPause.get();
      if (current != null && current.untilNanos - next.untilNanos >= 0) {
        return;
      }
      if (deliveryPause.compareAndSet(current, next)) {
        return;
      }
    }
  }

  /** Returns the remaining pause in milliseconds, or {@code 0} when delivery is not paused. */
  long remainingPauseMillis() {
    DeliveryPause current = deliveryPause.get();
    if (current == null) {
      return 0L;
    }
    long remainingNanos = current.untilNanos - System.nanoTime();
    if (remainingNanos <= 0) {
      return 0L;
    }
    return 1 + TimeUnit.NANOSECONDS.toMillis(remainingNanos - 1);
  }

  RudderHttpException deliveryPauseCause() {
    DeliveryPause current = deliveryPause.get();
    return current != null ? current.cause : null;
  }

  private void notifySuccessCallbacks(Batch batch) {
    for (Message message : batch.batch()) {
      for (Callback callback : callbacks) {
        try {
          callback.success(message);
        } catch (RuntimeException callbackException) {
          log.print(
              ERROR,
              callbackException,
              "Success callback threw for message %s.",
              message.messageId());
        }
      }
    }
  }

  private void notifyFailureCallbacks(Batch batch, Exception exception) {
    for (Message message : batch.batch()) {
      for (Callback callback : callbacks) {
        try {
          callback.failure(message, exception);
        } catch (RuntimeException callbackException) {
          log.print(
              ERROR,
              callbackException,
              "Failure callback threw for message %s.",
              message.messageId());
        }
      }
    }
  }

  private void failPendingRetries() {
    for (PendingRetry pending : new ArrayList<>(pendingRetries)) {
      if (pending.claimed.compareAndSet(false, true)) {
        pendingRetries.remove(pending);
        notifyFailureCallbacks(pending.batch, pending.lastFailure);
      }
    }
  }

  private ScheduledFuture<?> scheduleCallCancellation(
      final Call<ResponseBody> call, long delayMillis) {
    if (delayMillis <= 0 || isShutDown.get()) {
      return null;
    }
    try {
      return flushScheduler.schedule(
          new Runnable() {
            @Override
            public void run() {
              call.cancel();
            }
          },
          delayMillis,
          TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException ignored) {
      return null;
    }
  }

  private boolean scheduleDelayedRetry(
      final Batch batch,
      final Backo backo,
      final int remainingRetries,
      final int priorAttempts,
      final long maxRetryCycleMillis,
      long delayMillis,
      final Exception lastFailure) {
    if (isShutDown.get()) {
      return false;
    }
    final PendingRetry pending = new PendingRetry(batch, lastFailure);
    pendingRetries.add(pending);
    try {
      flushScheduler.schedule(
          new Runnable() {
            @Override
            public void run() {
              if (!pending.claimed.compareAndSet(false, true)) {
                return;
              }
              pendingRetries.remove(pending);
              if (isShutDown.get()) {
                notifyFailureCallbacks(batch, lastFailure);
                return;
              }
              try {
                batchExecutor.submit(
                    new BatchUploadTask(
                        AnalyticsClient.this,
                        backo,
                        batch,
                        remainingRetries,
                        priorAttempts,
                        maxRetryCycleMillis,
                        lastFailure));
              } catch (RejectedExecutionException rejected) {
                notifyFailureCallbacks(batch, lastFailure);
              }
            }
          },
          delayMillis,
          TimeUnit.MILLISECONDS);
      return true;
    } catch (RejectedExecutionException rejected) {
      if (pending.claimed.compareAndSet(false, true)) {
        pendingRetries.remove(pending);
        return false;
      }
      // Shutdown already claimed this pending retry and invoked failure callbacks.
      return true;
    }
  }

  private void waitForLooperCompletion() {
    if (looperFuture == null) return;

    try {
      looperFuture.get(LOOPER_COMPLETION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException exception) {
      log.print(ERROR, exception, "Interrupted while waiting for looper to complete.");
      Thread.currentThread().interrupt();
      if (!looperFuture.isDone()) looperFuture.cancel(true);
    } catch (Exception exception) {
      log.print(ERROR, exception, "Error waiting for looper to complete.");
      if (!looperFuture.isDone()) looperFuture.cancel(true);
    }
  }

  public void shutdownAndWait(ExecutorService executor, String name) {
    try {
      executor.shutdown();
      final boolean executorTerminated = executor.awaitTermination(1, TimeUnit.SECONDS);

      log.print(
          VERBOSE,
          "%s executor %s.",
          name,
          executorTerminated ? "terminated normally" : "timed out");
    } catch (InterruptedException e) {
      log.print(ERROR, e, "Interrupted while stopping %s executor.", name);
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Looper runs on a background thread and takes messages from the queue. Once it collects enough
   * messages, it triggers a flush.
   */
  class Looper implements Runnable {
    private boolean stop;

    public Looper() {
      this.stop = false;
    }

    @Override
    public void run() {
      LinkedList<Message> messages = new LinkedList<>();
      AtomicInteger currentBatchSize = new AtomicInteger();
      boolean batchSizeLimitReached = false;
      int contextSize = getGsonInstance().toJson(CONTEXT).getBytes(ENCODING).length;
      try {
        while (!stop) {
          Message message = messageQueue.take();

          if (message == StopMessage.STOP) {
            log.print(VERBOSE, "Stopping the Looper");
            stop = true;
          } else if (message == FlushMessage.POISON) {
            if (!messages.isEmpty()) {
              log.print(VERBOSE, "Flushing messages.");
            }
          } else {
            // we do  +1 because we are accounting for this new message we just took from the queue
            // which is not in list yet
            // need to check if this message is going to make us go over the limit considering
            // default batch size as well
            int defaultBatchSize =
                BatchUtility.getBatchDefaultSize(contextSize, messages.size() + 1);
            int msgSize = messageSizeInBytes(message);
            if (currentBatchSize.get() + msgSize + defaultBatchSize <= BATCH_MAX_SIZE) {
              messages.add(message);
              currentBatchSize.addAndGet(msgSize);
            } else {
              // put message that did not make the cut this time back on the queue, we already took
              // this message if we dont put it back its lost
              // we take care of that after submitting the batch
              batchSizeLimitReached = true;
            }
          }

          Boolean isBlockingSignal = message == FlushMessage.POISON || message == StopMessage.STOP;
          Boolean isOverflow = messages.size() >= size;

          if (!messages.isEmpty() && (isOverflow || isBlockingSignal || batchSizeLimitReached)) {
            Batch batch = Batch.create(CONTEXT, new ArrayList<>(messages));
            log.print(
                VERBOSE,
                "Batching %s message(s) into batch %s.",
                batch.batch().size(),
                batch.sequence());
            batchExecutor.submit(
                BatchUploadTask.create(AnalyticsClient.this, batch, maximumRetries));

            currentBatchSize.set(0);
            messages.clear();
            if (batchSizeLimitReached) {
              // If this is true that means the last message that would make us go over the limit
              // was not added,
              // add it to the now cleared messages list so its not lost
              messages.add(message);
            }
            batchSizeLimitReached = false;
          }
        }
      } catch (InterruptedException e) {
        log.print(DEBUG, "Looper interrupted while polling for messages.");
        Thread.currentThread().interrupt();
      }
      log.print(VERBOSE, "Looper stopped");
    }
  }

  static class BatchUploadTask implements Runnable {
    private static final long MAX_RETRY_AFTER_MILLIS = TimeUnit.MINUTES.toMillis(5);
    static final long DEFAULT_MAX_RETRY_CYCLE_MILLIS = TimeUnit.SECONDS.toMillis(45);
    private static final Backo BACKO =
        Backo.builder() //
            .base(TimeUnit.SECONDS, 1) //
            .cap(TimeUnit.SECONDS, 15) //
            .jitter(1) //
            .build();

    private static final Map<Integer, String> STATUS_TEXTS = createStatusTexts();

    private final AnalyticsClient client;
    private final Backo backo;
    final Batch batch;
    private final int maxRetries;
    private final int priorAttempts;
    private final long maxRetryCycleMillis;
    private final Exception priorFailure;
    private long retryAfterMillis;
    private RudderHttpException lastHttpException;
    private IOException lastIoException;

    static BatchUploadTask create(AnalyticsClient client, Batch batch, int maxRetries) {
      return new BatchUploadTask(
          client, BACKO, batch, maxRetries, 0, DEFAULT_MAX_RETRY_CYCLE_MILLIS);
    }

    BatchUploadTask(AnalyticsClient client, Backo backo, Batch batch, int maxRetries) {
      this(client, backo, batch, maxRetries, 0, DEFAULT_MAX_RETRY_CYCLE_MILLIS);
    }

    BatchUploadTask(
        AnalyticsClient client,
        Backo backo,
        Batch batch,
        int maxRetries,
        long maxRetryCycleMillis) {
      this(client, backo, batch, maxRetries, 0, maxRetryCycleMillis);
    }

    BatchUploadTask(
        AnalyticsClient client,
        Backo backo,
        Batch batch,
        int maxRetries,
        int priorAttempts,
        long maxRetryCycleMillis) {
      this(client, backo, batch, maxRetries, priorAttempts, maxRetryCycleMillis, null);
    }

    BatchUploadTask(
        AnalyticsClient client,
        Backo backo,
        Batch batch,
        int maxRetries,
        int priorAttempts,
        long maxRetryCycleMillis,
        Exception priorFailure) {
      this.client = client;
      this.batch = batch;
      this.backo = backo;
      this.maxRetries = maxRetries;
      this.priorAttempts = priorAttempts;
      this.maxRetryCycleMillis = maxRetryCycleMillis;
      this.priorFailure = priorFailure;
    }

    private void notifyCallbacksWithException(Batch batch, Exception exception) {
      client.notifyFailureCallbacks(batch, exception);
    }

    /** Returns {@code true} to indicate a batch should be retried. {@code false} otherwise. */
    boolean upload() {
      return upload(0L);
    }

    boolean upload(long remainingMillis) {
      retryAfterMillis = 0;
      lastHttpException = null;
      lastIoException = null;
      client.log.print(VERBOSE, "Uploading batch %s.", batch.sequence());

      ScheduledFuture<?> cancelFuture = null;
      try {
        Call<ResponseBody> call = client.service.upload(client.uploadUrl, batch);
        TransportResult result;
        if (remainingMillis > 0) {
          long existingTimeoutNanos = call.timeout().timeoutNanos();
          long budgetNanos = TimeUnit.MILLISECONDS.toNanos(remainingMillis);
          if (existingTimeoutNanos <= 0 || budgetNanos < existingTimeoutNanos) {
            call.timeout().timeout(remainingMillis, TimeUnit.MILLISECONDS);
          }
          cancelFuture = client.scheduleCallCancellation(call, remainingMillis);
          result = client.executeWithDeadline(call, remainingMillis);
        } else {
          result = executeCall(call, new AtomicReference<CapturedHttpError>());
        }

        if (result.response != null) {
          Response<ResponseBody> response = result.response;
          if (response.isSuccessful()) {
            closeQuietly(response.body());
            client.log.print(VERBOSE, "Uploaded batch %s.", batch.sequence());
            client.notifySuccessCallbacks(batch);
            return false;
          }

          return handleNonSuccessfulResponse(
              response.code(),
              response.message(),
              response.headers().get("Retry-After"),
              readErrorBody(response));
        }

        CapturedHttpError captured = result.captured;
        if (captured != null) {
          return handleNonSuccessfulResponse(
              captured.statusCode,
              captured.statusMessage,
              captured.retryAfterHeader,
              captured.errorBody);
        }
        lastIoException = result.failure;
        client.log.print(
            DEBUG, result.failure, "Could not upload batch %s. Retrying.", batch.sequence());

        return true;
      } catch (Exception exception) {
        client.log.print(DEBUG, "Could not upload batch %s. Giving up.", batch.sequence());

        notifyCallbacksWithException(batch, exception);

        return false;
      } finally {
        if (cancelFuture != null) {
          cancelFuture.cancel(false);
        }
      }
    }

    private boolean handleNonSuccessfulResponse(
        int status, String rawMessage, String retryAfterHeader, String rawErrorBody) {
      String statusText = resolveStatusText(status, rawMessage);
      String reason = extractServerReason(rawErrorBody);
      if (is5xx(status)) {
        lastHttpException = new RudderHttpException(status, statusText, reason);
        retryAfterMillis = parseRetryAfterMillis(retryAfterHeader, System.currentTimeMillis());
        client.log.print(
            DEBUG, "Could not upload batch %s due to server error. Retrying.", batch.sequence());
        return true;
      } else if (status == 429) {
        lastHttpException = new RudderHttpException(status, statusText, reason);
        retryAfterMillis = parseRetryAfterMillis(retryAfterHeader, System.currentTimeMillis());
        client.log.print(
            DEBUG, "Could not upload batch %s due to rate limiting. Retrying.", batch.sequence());
        return true;
      }

      client.log.print(DEBUG, "Could not upload batch %s. Giving up.", batch.sequence());
      notifyCallbacksWithException(batch, new RudderHttpException(status, statusText, reason));

      return false;
    }

    @Override
    public void run() {
      long deadlineNanos =
          maxRetryCycleMillis > 0
              ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxRetryCycleMillis)
              : 0L;
      int attemptsMade = priorAttempts;
      boolean budgetExceeded = false;
      for (int attempt = 0; attempt <= maxRetries; attempt++) {
        // A 429 for any batch of this client pauses delivery. Wait out the pause before this
        // attempt, so that no batch bypasses the server's Retry-After.
        boolean waitedForPause = false;
        long pauseMillis;
        while ((pauseMillis = client.remainingPauseMillis()) > 0) {
          if (deadlineNanos > 0 && pauseMillis >= remainingMillis(deadlineNanos)) {
            Exception pendingFailure = currentFailure(attemptsMade);
            if (client.scheduleDelayedRetry(
                batch,
                backo,
                maxRetries - attempt,
                attemptsMade,
                maxRetryCycleMillis,
                pauseMillis,
                pendingFailure)) {
              client.log.print(
                  DEBUG,
                  "Delivery is paused by Retry-After. Scheduled batch %s in %s ms.",
                  batch.sequence(),
                  pauseMillis);
              return;
            }
            notifyCallbacksWithException(batch, pendingFailure);
            return;
          }
          if (!sleepOrReportFailure(pauseMillis, attemptsMade)) {
            return;
          }
          waitedForPause = true;
        }

        long remainingMillis = remainingMillis(deadlineNanos);
        if (deadlineNanos > 0 && (attempt > 0 || waitedForPause) && remainingMillis <= 0) {
          Exception pendingFailure = currentFailure(attemptsMade);
          if (client.scheduleDelayedRetry(
              batch,
              backo,
              maxRetries - attempt,
              attemptsMade,
              maxRetryCycleMillis,
              0L,
              pendingFailure)) {
            client.log.print(
                DEBUG,
                "Scheduled delayed retry for batch %s after cycle deadline elapsed.",
                batch.sequence());
            return;
          }
          budgetExceeded = true;
          break;
        }

        attemptsMade++;
        boolean retry = upload(deadlineNanos > 0 ? Math.max(remainingMillis, 1L) : 0L);
        if (!retry) return;

        long sleepMillis =
            retryAfterMillis > 0 ? retryAfterMillis : backo.backoff(attemptsMade - 1);
        if (lastHttpException != null && lastHttpException.getStatusCode() == 429) {
          client.pauseDelivery(sleepMillis, lastHttpException);
        }
        if (attempt == maxRetries) {
          break;
        }

        if (deadlineNanos > 0) {
          remainingMillis = remainingMillis(deadlineNanos);
          if (remainingMillis <= 0 || sleepMillis > remainingMillis) {
            Exception pendingFailure = currentFailure(attemptsMade);
            if (client.scheduleDelayedRetry(
                batch,
                backo,
                maxRetries - attempt - 1,
                attemptsMade,
                maxRetryCycleMillis,
                Math.max(sleepMillis, 1L),
                pendingFailure)) {
              client.log.print(
                  DEBUG,
                  "Scheduled delayed retry for batch %s in %s ms.",
                  batch.sequence(),
                  sleepMillis);
              return;
            }
            budgetExceeded = true;
            break;
          }
        }

        if (sleepMillis > 0 && !sleepOrReportFailure(sleepMillis, attemptsMade)) {
          return;
        }
      }

      client.log.print(ERROR, "Could not upload batch %s. Retries exhausted.", batch.sequence());
      notifyCallbacksWithException(batch, buildExhaustedException(attemptsMade, budgetExceeded));
    }

    private static long remainingMillis(long deadlineNanos) {
      return deadlineNanos > 0
          ? TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
          : 0L;
    }

    /** Waits between attempts. Tests override this method to simulate a late wake. */
    void sleep(long millis) throws InterruptedException {
      Thread.sleep(millis);
    }

    private boolean sleepOrReportFailure(long millis, int attemptsMade) {
      try {
        sleep(millis);
        return true;
      } catch (InterruptedException e) {
        client.log.print(
            DEBUG, "Thread interrupted while backing off for batch %s.", batch.sequence());
        Thread.currentThread().interrupt();
        notifyCallbacksWithException(batch, currentFailure(attemptsMade));
        return false;
      }
    }

    /**
     * The failure to report if this batch stops now: this task's last failure, the failure from an
     * earlier cycle, or the {@code 429} that paused delivery before any attempt.
     */
    private Exception currentFailure(int attemptsMade) {
      if (lastHttpException != null || lastIoException != null) {
        return buildExhaustedException(attemptsMade, false);
      }
      if (priorFailure != null) {
        return priorFailure;
      }
      RudderHttpException pauseCause = client.deliveryPauseCause();
      if (pauseCause != null) {
        String attemptLabel = attemptsMade == 1 ? "1 attempt" : attemptsMade + " attempts";
        return new RudderHttpException(
            pauseCause.getStatusCode(),
            pauseCause.getStatusText(),
            pauseCause.getReason(),
            "Delivery paused by rate limiting after " + attemptLabel);
      }
      return buildExhaustedException(attemptsMade, false);
    }

    private static void closeQuietly(ResponseBody body) {
      if (body == null) {
        return;
      }
      try {
        body.close();
      } catch (RuntimeException ignored) {
        // Ignore close errors after receiving a 2xx response.
      }
    }

    private Exception buildExhaustedException(int attemptsMade, boolean budgetExceeded) {
      String attemptLabel = attemptsMade == 1 ? "1 attempt" : attemptsMade + " attempts";
      String summary =
          budgetExceeded
              ? "Retry cycle budget exceeded after " + attemptLabel
              : "Upload failed after " + attemptLabel;
      if (lastHttpException != null) {
        return new RudderHttpException(
            lastHttpException.getStatusCode(),
            lastHttpException.getStatusText(),
            lastHttpException.getReason(),
            summary);
      }
      if (lastIoException != null) {
        String detail = lastIoException.getMessage();
        String message =
            detail != null && !detail.trim().isEmpty() ? summary + ": " + detail : summary;
        return new IOException(message, lastIoException);
      }
      return new IOException(summary);
    }

    private static String readErrorBody(Response<ResponseBody> response) {
      ResponseBody errorBody = response.errorBody();
      if (errorBody == null) {
        return "";
      }
      try {
        return errorBody.string();
      } catch (IOException ignored) {
        return "";
      } finally {
        errorBody.close();
      }
    }

    static String extractServerReason(String rawBody) {
      if (rawBody == null) {
        return "";
      }
      String trimmed = rawBody.trim();
      if (trimmed.isEmpty()) {
        return "";
      }
      try {
        JsonElement parsed = JsonParser.parseString(trimmed);
        if (parsed.isJsonObject()) {
          JsonObject obj = parsed.getAsJsonObject();
          for (String key : new String[] {"error", "message", "detail", "reason"}) {
            if (!obj.has(key) || obj.get(key).isJsonNull()) {
              continue;
            }
            JsonElement value = obj.get(key);
            if (value.isJsonPrimitive()) {
              String text = value.getAsString().trim();
              if (!text.isEmpty()) {
                return text;
              }
            } else if (value.isJsonObject()) {
              JsonObject nested = value.getAsJsonObject();
              if (nested.has("message") && nested.get("message").isJsonPrimitive()) {
                String text = nested.get("message").getAsString().trim();
                if (!text.isEmpty()) {
                  return text;
                }
              }
            }
          }
        }
      } catch (JsonSyntaxException ignored) {
        // Fall back to trimmed plain text body.
      }
      return trimmed;
    }

    static String resolveStatusText(int statusCode, String rawMessage) {
      if (rawMessage != null) {
        String trimmed = rawMessage.trim();
        if (!trimmed.isEmpty() && !"Response.error()".equals(trimmed)) {
          return trimmed;
        }
      }
      String standard = STATUS_TEXTS.get(statusCode);
      return standard != null ? standard : "";
    }

    private static Map<Integer, String> createStatusTexts() {
      Map<Integer, String> map = new HashMap<>();
      map.put(400, "Bad Request");
      map.put(401, "Unauthorized");
      map.put(402, "Payment Required");
      map.put(403, "Forbidden");
      map.put(404, "Not Found");
      map.put(405, "Method Not Allowed");
      map.put(406, "Not Acceptable");
      map.put(407, "Proxy Authentication Required");
      map.put(408, "Request Timeout");
      map.put(409, "Conflict");
      map.put(410, "Gone");
      map.put(411, "Length Required");
      map.put(412, "Precondition Failed");
      map.put(413, "Payload Too Large");
      map.put(414, "URI Too Long");
      map.put(415, "Unsupported Media Type");
      map.put(416, "Range Not Satisfiable");
      map.put(417, "Expectation Failed");
      map.put(418, "I'm a Teapot");
      map.put(421, "Misdirected Request");
      map.put(422, "Unprocessable Entity");
      map.put(423, "Locked");
      map.put(424, "Failed Dependency");
      map.put(425, "Too Early");
      map.put(426, "Upgrade Required");
      map.put(428, "Precondition Required");
      map.put(429, "Too Many Requests");
      map.put(431, "Request Header Fields Too Large");
      map.put(451, "Unavailable For Legal Reasons");
      map.put(500, "Internal Server Error");
      map.put(501, "Not Implemented");
      map.put(502, "Bad Gateway");
      map.put(503, "Service Unavailable");
      map.put(504, "Gateway Timeout");
      map.put(505, "HTTP Version Not Supported");
      map.put(506, "Variant Also Negotiates");
      map.put(507, "Insufficient Storage");
      map.put(508, "Loop Detected");
      map.put(510, "Not Extended");
      map.put(511, "Network Authentication Required");
      return Collections.unmodifiableMap(map);
    }

    private static boolean is5xx(int status) {
      return status >= 500 && status < 600;
    }

    static long parseRetryAfterMillis(String value, long nowMillis) {
      if (value == null || value.trim().isEmpty()) return 0;

      try {
        long seconds = Long.parseLong(value.trim());
        if (seconds <= 0) return 0;
        return Math.min(TimeUnit.SECONDS.toMillis(seconds), MAX_RETRY_AFTER_MILLIS);
      } catch (NumberFormatException ignored) {
        try {
          long retryAtMillis =
              ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                  .toInstant()
                  .toEpochMilli();
          return Math.min(Math.max(retryAtMillis - nowMillis, 0), MAX_RETRY_AFTER_MILLIS);
        } catch (DateTimeParseException invalidDate) {
          return 0;
        }
      }
    }
  }

  public static class BatchUtility {

    /**
     * Method to determine what is the expected default size of the batch regardless of messages
     *
     * <p>Sample batch:
     * {"batch":[{"type":"alias","messageId":"fc9198f9-d827-47fb-96c8-095bd3405d93","timestamp":"Nov
     * 18, 2021, 2:45:07
     * PM","userId":"jorgen25","integrations":{"someKey":{"data":"aaaaa"}},"previousId":"foo"},{"type":"alias",
     * "messageId":"3ce6f88c-36cb-4991-83f8-157e10261a89","timestamp":"Nov 18, 2021, 2:45:07
     * PM","userId":"jorgen25",
     * "integrations":{"someKey":{"data":"aaaaa"}},"previousId":"foo"},{"type":"alias",
     * "messageId":"a328d339-899a-4a14-9835-ec91e303ac4d","timestamp":"Nov 18, 2021, 2:45:07 PM",
     * "userId":"jorgen25","integrations":{"someKey":{"data":"aaaaa"}},"previousId":"foo"},{"type":"alias",
     * "messageId":"57b0ceb4-a1cf-4599-9fba-0a44c7041004","timestamp":"Nov 18, 2021, 2:45:07 PM",
     * "userId":"jorgen25","integrations":{"someKey":{"data":"aaaaa"}},"previousId":"foo"}],
     * "sentAt":"Nov 18, 2021, 2:45:07
     * PM","context":{"library":{"name":"analytics-java","version":"3.1.3"}},"sequence":1}
     *
     * <p>total size of batch : 886
     *
     * <p>BREAKDOWN: {"batch":[MESSAGE1,MESSAGE2,MESSAGE3,MESSAGE4],"sentAt":"MMM dd, yyyy, HH:mm:ss
     * tt","context":CONTEXT,"sequence":1}
     *
     * <p>so we need to account for: 1 -message size: 189 * 4 = 756 2 -context object size = 55 in
     * this sample -> 756 + 55 = 811 3 -Metadata (This has the sent data/sequence characters) +
     * extra chars (these are chars like "batch":[] or "context": etc and will be pretty much the
     * same length in every batch -> size is 73 --> 811 + 73 = 884 (well 72 actually, char 73 is the
     * sequence digit which we account for in point 5) 4 -Commas between each message, the total
     * number of commas is number_of_msgs - 1 = 3 -> 884 + 3 = 887 (sample is 886 because the hour
     * in sentData this time happens to be 2:45 but it could be 12:45 5 -Sequence Number increments
     * with every batch created
     *
     * <p>so formulae to determine the expected default size of the batch is
     *
     * @return: defaultSize = messages size + context size + metadata size + comma number + sequence
     *     digits
     * @return
     */
    private static int getBatchDefaultSize(int contextSize, int currentMessageNumber) {
      // sample data: {"batch":[],"sentAt":"MMM dd, yyyy, HH:mm:ss tt","context":,"sequence":1} - 73
      int metadataExtraCharsSize = 73;
      int commaNumber = currentMessageNumber - 1;

      return contextSize
          + metadataExtraCharsSize
          + commaNumber
          + String.valueOf(Integer.MAX_VALUE).length();
    }
  }
}
