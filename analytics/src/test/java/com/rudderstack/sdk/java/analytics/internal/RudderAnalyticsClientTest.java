package com.rudderstack.sdk.java.analytics.internal;

import static com.rudderstack.sdk.java.analytics.internal.FlushMessage.POISON;
import static com.rudderstack.sdk.java.analytics.internal.StopMessage.STOP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.MockitoAnnotations.openMocks;

import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.DeliveryException.Kind;
import com.rudderstack.sdk.java.analytics.Log;
import com.rudderstack.sdk.java.analytics.RudderHttpException;
import com.rudderstack.sdk.java.analytics.TestUtils.MessageBuilderTest;
import com.rudderstack.sdk.java.analytics.http.RudderService;
import com.rudderstack.sdk.java.analytics.internal.AnalyticsClient.BatchUploadTask;
import com.rudderstack.sdk.java.analytics.messages.Batch;
import com.rudderstack.sdk.java.analytics.messages.Message;
import com.rudderstack.sdk.java.analytics.messages.TrackMessage;
import com.segment.backo.Backo;
import com.squareup.burst.BurstJUnit4;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.InOrder;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.mock.Calls;

@RunWith(BurstJUnit4.class) //
public class RudderAnalyticsClientTest {
  // Backo instance for testing which trims down the wait times.
  private static final Backo BACKO =
      Backo.builder().base(TimeUnit.NANOSECONDS, 1).factor(1).build();

  private int DEFAULT_RETRIES = 10;
  private int MAX_BATCH_SIZE = 1024 * 500; // 500kb
  private int MAX_MSG_SIZE = 1024 * 32; // 32kb //This is the limit for a message object
  private int MSG_MAX_CREATE_SIZE =
          MAX_MSG_SIZE
                  - 512; // Once we create msg object with this size it barely below 32 threshold so good
  // for tests

  @Test
  public void shouldBeAbleToCalculateMessageSize() {
    AnalyticsClient client = newClient();
    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property1", generateDataOfSize(1024 * 33));

    TrackMessage bigMessage =
            TrackMessage.builder("Big Event").userId("bar").properties(properties).build();
    client.enqueue(bigMessage);

    // can't test for exact size cause other attributes come in play
    assertThat(client.messageSizeInBytes(bigMessage)).isGreaterThan(1024 * 33);
  }
  Log log = Log.NONE;

  ThreadFactory threadFactory;
  @Spy LinkedBlockingQueue<Message> messageQueue;
  @Mock RudderService rudderService;
  @Mock ExecutorService batchExecutor;
  ExecutorService httpExecutor = Executors.newSingleThreadExecutor();

  @After
  public void stopHttpExecutor() {
    httpExecutor.shutdownNow();
  }
  @Mock Callback callback;
  @Mock ResponseBody response;

  AtomicBoolean isShutDown;

  @Before
  public void setUp() {
    openMocks(this);

    isShutDown = new AtomicBoolean(false);
    threadFactory = Executors.defaultThreadFactory();
  }

  // Defers loading the client until tests can initialize all required
  // dependencies.
  AnalyticsClient newClient() {
    return new AnalyticsClient(
            messageQueue,
            null,
            rudderService,
            50,
            TimeUnit.HOURS.toMillis(1),
            0,
            MAX_BATCH_SIZE,
            log,
            threadFactory,
            batchExecutor,
            httpExecutor,
            Collections.singletonList(callback),
            isShutDown);
  }

  @Test
  public void enqueueAddsToQueue(MessageBuilderTest builder) throws InterruptedException {
    AnalyticsClient client = newClient();

    Message message = builder.get().userId("prateek").build();
    client.enqueue(message);

    verify(messageQueue).put(message);
  }

  @Test
  public void shutdown() throws InterruptedException {
    messageQueue = new LinkedBlockingQueue<>();
    AnalyticsClient client = newClient();

    client.shutdown();

    verify(batchExecutor).shutdown();
    verify(batchExecutor).awaitTermination(1, TimeUnit.SECONDS);
  }

  @Test
  public void flushInsertsPoison() throws InterruptedException {
    AnalyticsClient client = newClient();

    client.signalFlush();

    verify(messageQueue).put(FlushMessage.POISON);
  }

  /** Wait until the queue is drained. */
  static void wait(Queue<?> queue) {
    // noinspection StatementWithEmptyBody
    while (queue.size() > 0) {}
  }

  /**
   * Verify that a {@link BatchUploadTask} was submitted to the executor, and return the {@link
   * BatchUploadTask#batch} it was uploading..
   */
  static Batch captureBatch(ExecutorService executor) {
    final ArgumentCaptor<Runnable> runnableArgumentCaptor = ArgumentCaptor.forClass(Runnable.class);
    verify(executor, timeout(1000)).submit(runnableArgumentCaptor.capture());
    final BatchUploadTask task = (BatchUploadTask) runnableArgumentCaptor.getValue();
    return task.batch;
  }

  private static String generateDataOfSize(int msgSize) {
    char[] chars = new char[msgSize];
    Arrays.fill(chars, 'a');

    return new String(chars);
  }

  private static String generateDataOfSizeSpecialChars(
      int sizeInBytes, boolean slightlyBelowLimit) {
    StringBuilder builder = new StringBuilder();
    Character[] specialChars = new Character[] {'$', '¢', 'ह', '€', '한', '©', '¶'};
    int currentSize = 0;
    String smileyFace = "\uD83D\uDE01";
    // 😁 = '\uD83D\uDE01';
    Random rand = new Random();
    int loopCount = 1;
    while (currentSize < sizeInBytes) {
      int randomNum;
      // decide if regular/special character
      if (loopCount > 3 && loopCount % 4 == 0) {
        randomNum = rand.nextInt(((specialChars.length - 1) - 0) + 1) + 0;
        builder.append(specialChars[randomNum]);
      } else if (loopCount > 9 && loopCount % 10 == 0) {
        builder.append(smileyFace);
      } else {
        // random letter from a - z
        randomNum = rand.nextInt(('z' - 'a') + 1) + 'a';
        builder.append((char) randomNum);
      }

      // check size so far
      String temp = builder.toString();
      currentSize = temp.getBytes(StandardCharsets.UTF_8).length;
      if (slightlyBelowLimit && ((sizeInBytes - currentSize) < 500)) {
        break;
      }
      loopCount++;
    }
    return builder.toString();
  }

  @Test
  public void flushSubmitsToExecutor() {
    messageQueue = new LinkedBlockingQueue<>();
    AnalyticsClient client = newClient();

    TrackMessage first = TrackMessage.builder("foo").userId("bar").build();
    TrackMessage second = TrackMessage.builder("qaz").userId("qux").build();
    client.enqueue(first);
    client.enqueue(second);
    client.signalFlush();
    wait(messageQueue);

    assertThat(captureBatch(batchExecutor).batch()).containsExactly(first, second);
  }

  @Test
  public void enqueueMaxTriggersFlush() {
    messageQueue = new LinkedBlockingQueue<>();
    AnalyticsClient client = newClient();

    // Enqueuing 51 messages (> 50) should trigger flush.
    for (int i = 0; i < 51; i++) {
      client.enqueue(TrackMessage.builder("Event " + i).userId("bar").build());
    }
    wait(messageQueue);

    // Verify that the executor saw the batch.
    assertThat(captureBatch(batchExecutor).batch()).hasSize(50);
  }

  @Test
  public void dontFlushUntilReachesMaxSize() throws InterruptedException {
    AnalyticsClient client = newClient();
    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property2", generateDataOfSize(MAX_BATCH_SIZE - 200));

    TrackMessage bigMessage =
        TrackMessage.builder("Big Event").userId("bar").properties(properties).build();
    client.enqueue(bigMessage);

    wait(messageQueue);

    verify(batchExecutor, never()).submit(any(Runnable.class));
  }

  /**
   * Modified this test case since we are changing logic to NOT allow messages bigger than 32 kbs
   * individually to be enqueued, hence had to lower the size of the generated msg here. chose
   * MSG_MAX_CREATE_SIZE because it will generate a message just below the limit of 32 kb after it
   * creates a Message object modified the number of events that will be created since the batch
   * creation logic was also changed to not allow batches larger than 500 kb meaning every 15/16
   * events the queue will be backPressured and poisoned/flushed (3 times) (purpose of test) AND
   * there will be 4 batches submitted (15 msgs, 1 msg, 15 msg, 15 msg) so purpose of test case
   * stands
   *
   * @throws InterruptedException
   */
  @Test
  public void flushHowManyTimesNecessaryToStayWithinLimit() throws InterruptedException {
    AnalyticsClient client =
            new AnalyticsClient(
                    messageQueue,
                    null,
                    rudderService,
                    7,
                    TimeUnit.HOURS.toMillis(1),
                    0,
                    MAX_BATCH_SIZE * 4,
                    log,
                    threadFactory,
                    batchExecutor,
                    httpExecutor,
                    Collections.singletonList(callback),
                    isShutDown);

    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property3", generateDataOfSize(MSG_MAX_CREATE_SIZE));

    for (int i = 0; i < 20; i++) {
      TrackMessage bigMessage =
          TrackMessage.builder("Big Event").userId("bar").properties(properties).build();
      client.enqueue(bigMessage);
//      verify(messageQueue).put(bigMessage);
    }

    wait(messageQueue);
//    /**
//     * modified from expected 4 to expected 3 times, since we removed the inner loop. The inner loop
//     * was forcing to message list created from the queue to keep making batches even if its a 1
//     * message batch until the message list is empty, that was forcing the code to make one last
//     * batch of 1 msg in size bumping the number of times a batch would be submitted from 3 to 4
//     */
    verify(batchExecutor, times(3)).submit(any(Runnable.class));
  }

  /**
   * Had to slightly change test case since we are now modifying the logic to NOT allow messages
   * above 32 KB in size So needed to change size of generated msg to MSG_MAX_CREATE_SIZE to keep
   * purpose of test case intact which is to test the scenario for several messages eventually
   * filling up the queue and flushing. Batches submitted will change from 1 to 2 because the queue
   * will be backpressured at 16 (at this point queue is over the 500KB batch limit so its flushed
   * and when batch is created 16 will be above 500kbs limit so it creates one batch for 15 msg and
   * another one for the remaining single message so 500kb limit per batch is not violated
   *
   * @throws InterruptedException
   */
  @Test
  public void flushWhenMultipleMessagesReachesMaxSize() throws InterruptedException {
    AnalyticsClient client = newClient();
    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property3", generateDataOfSize(MSG_MAX_CREATE_SIZE));

    for (int i = 0; i < 16; i++) {
      TrackMessage bigMessage =
          TrackMessage.builder("Big Event").userId("bar").properties(properties).build();
      client.enqueue(bigMessage);
    }
    wait(messageQueue);
    //max queue size of 50 will mean 16 items go in 1 queue
    verify(batchExecutor, times(1)).submit(any(Runnable.class));
  }

  @Test
  public void enqueueBeforeMaxDoesNotTriggerFlush() {
    messageQueue = new LinkedBlockingQueue<>();
    AnalyticsClient client = newClient();

    // Enqueuing 5 messages (< 50) should not trigger flush.
    for (int i = 0; i < 5; i++) {
      client.enqueue(TrackMessage.builder("Event " + i).userId("bar").build());
    }
    wait(messageQueue);

    // Verify that the executor didn't see anything.
    verify(batchExecutor, never()).submit(any(Runnable.class));
  }

  static Batch batchFor(Message message) {
    return Batch.create(Collections.<String, Object>emptyMap(), Collections.singletonList(message));
  }

  @Test
  public void batchRetriesForNetworkErrors() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    Response<ResponseBody> successResponse = Response.success(200, response);
    Response<ResponseBody> failureResponse = Response.error(429, ResponseBody.create(null, ""));

    // Throw a network error 3 times.
    when(rudderService.upload(null, batch))
            .thenReturn(Calls.response(failureResponse))
            .thenReturn(Calls.response(failureResponse))
            .thenReturn(Calls.response(failureResponse))
            .thenReturn(Calls.response(successResponse));

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    // Verify that we tried to upload 4 times, 3 failed and 1 succeeded.
    verify(rudderService, times(4)).upload(null, batch);
    verify(callback).success(trackMessage);
  }

  @Test
  public void batchRetriesForHTTP5xxErrors() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    // Throw a HTTP error 3 times.

    Response<ResponseBody> successResponse = Response.success(200, response);
    Response<ResponseBody> failResponse =
            Response.error(500, ResponseBody.create(null, "Server Error"));
    when(rudderService.upload(null, batch))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(successResponse));

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    // Verify that we tried to upload 4 times, 3 failed and 1 succeeded.
    verify(rudderService, times(4)).upload(null, batch);
    verify(callback).success(trackMessage);
  }

  @Test
  public void batchRetriesForHTTP429Errors() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    // Throw a HTTP error 3 times.
    Response<ResponseBody> successResponse = Response.success(200, response);
    Response<ResponseBody> failResponse =
            Response.error(429, ResponseBody.create(null, "Rate Limited"));
    when(rudderService.upload(null, batch))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(failResponse))
            .thenReturn(Calls.response(successResponse));

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    // Verify that we tried to upload 4 times, 3 failed and 1 succeeded.
    verify(rudderService, times(4)).upload(null, batch);
    verify(callback).success(trackMessage);
  }

  @Test
  public void parsesRetryAfterSecondsWithoutShorteningLargeValues() {
    assertThat(BatchUploadTask.parseRetryAfterMillis("2", 0)).isEqualTo(2000);
    assertThat(BatchUploadTask.parseRetryAfterMillis("9999", 0)).isEqualTo(9999000L);
    assertThat(BatchUploadTask.parseRetryAfterMillis("999999999999999999999999", 0))
        .isEqualTo(Long.MAX_VALUE);
  }

  @Test
  public void shortRetryAfterCannotReduceClientBackoff() {
    AnalyticsClient client = newClient();
    TrackMessage message = TrackMessage.builder("floor").userId("user").build();
    Batch batch = batchFor(message);
    when(rudderService.upload(null, batch))
        .thenReturn(Calls.response(rateLimited("1")))
        .thenReturn(Calls.response(Response.success(200, response)));
    Backo backoff =
        Backo.builder().base(TimeUnit.MINUTES, 1).cap(TimeUnit.MINUTES, 1).jitter(0).build();

    new BatchUploadTask(client, backoff, batch, 2, 3000, 2500).run();

    verify(rudderService, times(1)).upload(null, batch);
    ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(message), failure.capture());
    assertThat(((RudderHttpException) failure.getValue()).getKind())
        .isEqualTo(Kind.RETRY_EXHAUSTED);
  }

  @Test
  public void exhaustedBatchLeavesLongServerPauseInEffect() {
    AnalyticsClient client = newClient();
    TrackMessage message = TrackMessage.builder("long pause").userId("user").build();
    Batch batch = batchFor(message);
    when(rudderService.upload(null, batch)).thenReturn(Calls.response(rateLimited("9999")));

    new BatchUploadTask(client, BACKO, batch, 2).run();

    verify(rudderService, times(1)).upload(null, batch);
    verify(callback).failure(eq(message), any(RudderHttpException.class));
    assertThat(client.remainingPauseMillis()).isGreaterThan(TimeUnit.HOURS.toMillis(2));
  }

  @Test
  public void parsesRetryAfterHttpDate() {
    long now = Instant.parse("2026-08-17T10:00:00Z").toEpochMilli();
    String retryAfter =
        DateTimeFormatter.RFC_1123_DATE_TIME
            .format(Instant.ofEpochMilli(now + 3000).atZone(ZoneOffset.UTC));

    assertThat(BatchUploadTask.parseRetryAfterMillis(retryAfter, now)).isEqualTo(3000);
  }

  @Test
  public void ignoresInvalidOrExpiredRetryAfterValues() {
    long now = Instant.parse("2026-08-17T10:00:00Z").toEpochMilli();
    String expired =
        DateTimeFormatter.RFC_1123_DATE_TIME
            .format(Instant.ofEpochMilli(now - 1000).atZone(ZoneOffset.UTC));

    assertThat(BatchUploadTask.parseRetryAfterMillis("invalid", now)).isZero();
    assertThat(BatchUploadTask.parseRetryAfterMillis(expired, now)).isZero();
  }

  @Test
  public void batchDoesNotRetryForNon5xxAndNon429HTTPErrors() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    // Throw a HTTP error that should not be retried.
    Response<ResponseBody> failResponse =
            Response.error(404, ResponseBody.create(null, "Not Found"));
    when(rudderService.upload(null, batch)).thenReturn(Calls.response(failResponse));

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    // Verify we only tried to upload once.
    verify(rudderService).upload(null, batch);
    verify(callback).failure(eq(trackMessage), any(IOException.class));
  }

  @Test
  public void batchDoesNotRetryForNonNetworkErrors() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    Call<ResponseBody> networkFailure = Calls.failure(new RuntimeException());
    when(rudderService.upload(null, batch)).thenReturn(networkFailure);

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    // Verify we only tried to upload once.
    verify(rudderService).upload(null, batch);
    verify(callback).failure(eq(trackMessage), any(RuntimeException.class));
  }

  @Test
  public void givesUpAfterMaxRetries() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    when(rudderService.upload(null, batch))
            .thenAnswer(
                    new Answer<Call<ResponseBody>>() {
                      public Call<ResponseBody> answer(InvocationOnMock invocation) {
                        Response<ResponseBody> failResponse =
                                Response.error(429, ResponseBody.create(null, "Not Found"));
                        return Calls.response(failResponse);
                      }
                    });

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, 10);
    batchUploadTask.run();

    // DEFAULT_RETRIES == maxRetries
    // tries 11(one normal run + 10 retries) even though default is 50 in AnalyticsClient.java
    verify(rudderService, times(11)).upload(null, batch);
    ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(trackMessage), failure.capture());
    assertThat(failure.getValue()).isInstanceOf(RudderHttpException.class);
    RudderHttpException httpError = (RudderHttpException) failure.getValue();
    assertThat(httpError.getStatusCode()).isEqualTo(429);
    assertThat(httpError.getStatusText()).isEqualTo("Too Many Requests");
    assertThat(httpError.getReason()).isEqualTo("Not Found");
    assertThat(httpError.getMessage()).contains("Upload failed after 11 attempts");
  }

  @Test
  public void hasDefaultRetriesSetTo3() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    when(rudderService.upload(null, batch))
            .thenAnswer(
                    new Answer<Call<ResponseBody>>() {
                      public Call<ResponseBody> answer(InvocationOnMock invocation) {
                        Response<ResponseBody> failResponse =
                                Response.error(429, ResponseBody.create(null, "Not Found"));
                        return Calls.response(failResponse);
                      }
                    });

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, 3);
    batchUploadTask.run();

    // DEFAULT_RETRIES == maxRetries
    // tries 4 (one normal run + 3 retries)
    verify(rudderService, times(4)).upload(null, batch);
    ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(trackMessage), failure.capture());
    assertThat(failure.getValue()).isInstanceOf(RudderHttpException.class);
    RudderHttpException httpError = (RudderHttpException) failure.getValue();
    assertThat(httpError.getStatusCode()).isEqualTo(429);
    assertThat(httpError.getMessage()).contains("Upload failed after 4 attempts");
  }

  @Test
  public void flushWhenNotShutDown() throws InterruptedException {
    AnalyticsClient client = newClient();

    client.signalFlush();
    verify(messageQueue).put(POISON);
  }

  @Test
  public void flushWhenShutDown() throws InterruptedException {
    AnalyticsClient client = newClient();
    isShutDown.set(true);

    client.signalFlush();

    verify(messageQueue, times(0)).put(any(Message.class));
  }

  @Test
  public void enqueueWithRegularMessageWhenNotShutdown(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient client = newClient();

    final Message message = builder.get().userId("foo").build();
    client.enqueue(message);

    verify(messageQueue).put(message);
  }

  @Test
  public void enqueueWithRegularMessageWhenShutdown(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient client = newClient();
    isShutDown.set(true);

    client.enqueue(builder.get().userId("foo").build());

    verify(messageQueue, times(0)).put(any(Message.class));
  }

  @Test
  public void enqueueWithStopMessageWhenShutdown() throws InterruptedException {
    AnalyticsClient client = newClient();
    isShutDown.set(true);

    client.enqueue(STOP);

    verify(messageQueue).put(STOP);
  }

  @Test
  public void shutdownWhenAlreadyShutDown() throws InterruptedException {
    AnalyticsClient client = newClient();
    isShutDown.set(true);

    client.shutdown();

    verify(messageQueue, times(0)).put(any(Message.class));
    verifyNoInteractions(batchExecutor, callback, rudderService);
  }

  @Test
  public void shutdownWithNoMessageInTheQueue() throws InterruptedException {
    AnalyticsClient client = newClient();
    client.shutdown();

    verify(messageQueue).put(STOP);
    verify(batchExecutor).shutdown();
    verify(batchExecutor).awaitTermination(1, TimeUnit.SECONDS);
    verifyNoMoreInteractions(batchExecutor);
  }

  @Test
  public void shutdownWithMessagesInTheQueue(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient client = newClient();

    client.enqueue(builder.get().userId("foo").build());
    client.shutdown();

    verify(messageQueue).put(STOP);
    verify(batchExecutor).shutdown();
    verify(batchExecutor).awaitTermination(1, TimeUnit.SECONDS);
    verify(batchExecutor).submit(any(AnalyticsClient.BatchUploadTask.class));

    InOrder shutdownOrder = inOrder(batchExecutor);
    shutdownOrder.verify(batchExecutor).submit(any(AnalyticsClient.BatchUploadTask.class));
    shutdownOrder.verify(batchExecutor).shutdown();
  }

  @Test
  public void neverRetries() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    when(rudderService.upload(null, batch))
            .thenAnswer(
                    new Answer<Call<ResponseBody>>() {
                      public Call<ResponseBody> answer(InvocationOnMock invocation) {
                        Response<ResponseBody> failResponse =
                                Response.error(429, ResponseBody.create(null, "Not Found"));
                        return Calls.response(failResponse);
                      }
                    });

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, 0);
    batchUploadTask.run();

    // runs once but never retries
    verify(rudderService, times(1)).upload(null, batch);
    ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(trackMessage), failure.capture());
    assertThat(failure.getValue()).isInstanceOf(RudderHttpException.class);
    RudderHttpException httpError = (RudderHttpException) failure.getValue();
    assertThat(httpError.getStatusCode()).isEqualTo(429);
    assertThat(httpError.getMessage()).contains("Upload failed after 1 attempt");
  }

  @Test
  public void reportsHttpStatusCodeTextAndServerReasonOnTerminalFailure() {
    AnalyticsClient client = newClient();
    TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
    Batch batch = batchFor(trackMessage);

    Response<ResponseBody> failResponse =
        Response.error(
            401, ResponseBody.create(null, "{\"error\":\"Invalid Write Key\"}"));
    when(rudderService.upload(null, batch)).thenReturn(Calls.response(failResponse));

    BatchUploadTask batchUploadTask = new BatchUploadTask(client, BACKO, batch, DEFAULT_RETRIES);
    batchUploadTask.run();

    verify(rudderService, times(1)).upload(null, batch);
    ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(trackMessage), failure.capture());
    assertThat(failure.getValue()).isInstanceOf(RudderHttpException.class);
    RudderHttpException httpError = (RudderHttpException) failure.getValue();
    assertThat(httpError.getStatusCode()).isEqualTo(401);
    assertThat(httpError.getStatusText()).isEqualTo("Unauthorized");
    assertThat(httpError.getReason()).isEqualTo("Invalid Write Key");
    assertThat(httpError.getMessage())
        .contains("401")
        .contains("Unauthorized")
        .contains("Invalid Write Key");
  }

  @Test
  public void reportsNestedJsonReasonAndTransportCauseOnRetryExhaustion() {
    AnalyticsClient client = newClient();
    TrackMessage first = TrackMessage.builder("first").userId("bar").build();
    Batch firstBatch = batchFor(first);

    when(rudderService.upload(null, firstBatch))
        .thenAnswer(
            invocation ->
                Calls.response(
                    Response.error(
                        503,
                        ResponseBody.create(
                            null, "{\"error\":{\"message\":\"backend overloaded\"}}"))));

    new BatchUploadTask(client, BACKO, firstBatch, 1).run();

    ArgumentCaptor<Throwable> firstFailure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(first), firstFailure.capture());
    assertThat(firstFailure.getValue()).isInstanceOf(RudderHttpException.class);
    RudderHttpException httpError = (RudderHttpException) firstFailure.getValue();
    assertThat(httpError.getStatusCode()).isEqualTo(503);
    assertThat(httpError.getStatusText()).isEqualTo("Service Unavailable");
    assertThat(httpError.getReason()).isEqualTo("backend overloaded");

    TrackMessage second = TrackMessage.builder("second").userId("bar").build();
    Batch secondBatch = batchFor(second);
    IOException networkError = new IOException("connection refused");
    when(rudderService.upload(null, secondBatch)).thenAnswer(invocation -> Calls.failure(networkError));

    new BatchUploadTask(client, BACKO, secondBatch, 1).run();

    ArgumentCaptor<Throwable> secondFailure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(second), secondFailure.capture());
    assertThat(secondFailure.getValue())
        .isInstanceOf(IOException.class)
        .hasCause(networkError)
        .hasMessageContaining("connection refused");
  }

  @Test
  public void schedulesBackgroundRetryWhenBackoffExceedsCycleBudgetAndTracksCumulativeAttempts()
      throws Exception {
    ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
    AnalyticsClient client =
        new AnalyticsClient(
            new LinkedBlockingQueue<Message>(),
            null,
            rudderService,
            50,
            TimeUnit.HOURS.toMillis(1),
            1,
            MAX_BATCH_SIZE,
            log,
            threadFactory,
            batchExecutor,
            httpExecutor,
            Collections.singletonList(callback),
            isShutDown);
    try {
      TrackMessage first = TrackMessage.builder("recover").userId("bar").build();
      Batch firstBatch = batchFor(first);
      Backo slowBacko =
          Backo.builder().base(TimeUnit.SECONDS, 2).cap(TimeUnit.SECONDS, 2).build();

      when(rudderService.upload(null, firstBatch))
          .thenReturn(
              Calls.response(
                  Response.error(
                      503, ResponseBody.create(null, "{\"message\":\"upstream unavailable\"}"))))
          .thenReturn(Calls.response(Response.success(200, response)));

      new BatchUploadTask(client, slowBacko, firstBatch, 1, 1000).run();
      verify(batchExecutor, timeout(10000)).submit(retry.capture());
      verify(callback, never()).success(first);
      retry.getValue().run();

      verify(callback, timeout(2000)).success(first);
      verify(callback, never()).failure(eq(first), any(Throwable.class));

      TrackMessage second = TrackMessage.builder("exhaust").userId("bar").build();
      Batch secondBatch = batchFor(second);
      when(rudderService.upload(null, secondBatch))
          .thenAnswer(
              invocation ->
                  Calls.response(
                      Response.error(
                          503, ResponseBody.create(null, "{\"message\":\"still failing\"}"))));

      new BatchUploadTask(client, slowBacko, secondBatch, 1, 1000).run();
      verify(batchExecutor, timeout(10000).times(2)).submit(retry.capture());
      verify(callback, never()).failure(eq(second), any(Throwable.class));
      retry.getValue().run();

      ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
      verify(callback, timeout(2000)).failure(eq(second), failure.capture());
      assertThat(failure.getValue()).isInstanceOf(RudderHttpException.class);
      RudderHttpException httpError = (RudderHttpException) failure.getValue();
      assertThat(httpError.getStatusCode()).isEqualTo(503);
      assertThat(httpError.getReason()).isEqualTo("still failing");
      assertThat(httpError.getMessage()).contains("Upload failed after 2 attempts");
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void preservesShorterCallerConfiguredCallTimeout() {
    AnalyticsClient client = newClient();
    try {
      TrackMessage trackMessage = TrackMessage.builder("short-timeout").userId("bar").build();
      Batch batch = batchFor(trackMessage);
      final okio.Timeout shortTimeout = new okio.Timeout().timeout(80, TimeUnit.MILLISECONDS);
      Call<ResponseBody> callWithShortTimeout =
          new Call<ResponseBody>() {
            @Override
            public Response<ResponseBody> execute() {
              return Response.success(200, response);
            }

            @Override
            public void enqueue(retrofit2.Callback<ResponseBody> cb) {}

            @Override
            public boolean isExecuted() {
              return false;
            }

            @Override
            public void cancel() {}

            @Override
            public boolean isCanceled() {
              return false;
            }

            @Override
            public Call<ResponseBody> clone() {
              return this;
            }

            @Override
            public okhttp3.Request request() {
              return new okhttp3.Request.Builder()
                  .url("https://dataplane.example.com/v1/batch")
                  .build();
            }

            @Override
            public okio.Timeout timeout() {
              return shortTimeout;
            }
          };

      when(rudderService.upload(null, batch)).thenReturn(callWithShortTimeout);

      new BatchUploadTask(client, BACKO, batch, 1, 1000).run();

      assertThat(shortTimeout.timeoutNanos()).isEqualTo(TimeUnit.MILLISECONDS.toNanos(80));
      verify(callback).success(trackMessage);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void resolvesStandardStatusTextWhenHttp2ReasonPhraseIsEmpty() {
    AnalyticsClient client = newClient();
    TrackMessage first = TrackMessage.builder("first").userId("bar").build();
    Batch firstBatch = batchFor(first);
    okhttp3.Request fakeReq = new okhttp3.Request.Builder().url("https://dataplane.example.com/v1/batch").build();

    okhttp3.Response raw405 =
        new okhttp3.Response.Builder()
            .request(fakeReq)
            .protocol(okhttp3.Protocol.HTTP_2)
            .code(405)
            .message("")
            .body(ResponseBody.create(null, "{\"error\":\"method denied\"}"))
            .build();
    when(rudderService.upload(null, firstBatch))
        .thenReturn(Calls.response(Response.error(raw405.body(), raw405)));

    new BatchUploadTask(client, BACKO, firstBatch, 1).run();

    ArgumentCaptor<Throwable> firstFailure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(first), firstFailure.capture());
    RudderHttpException err405 = (RudderHttpException) firstFailure.getValue();
    assertThat(err405.getStatusCode()).isEqualTo(405);
    assertThat(err405.getStatusText()).isEqualTo("Method Not Allowed");
    assertThat(err405.getReason()).isEqualTo("method denied");

    TrackMessage second = TrackMessage.builder("second").userId("bar").build();
    Batch secondBatch = batchFor(second);
    when(rudderService.upload(null, secondBatch))
        .thenAnswer(
            invocation -> {
              okhttp3.Response raw501 =
                  new okhttp3.Response.Builder()
                      .request(fakeReq)
                      .protocol(okhttp3.Protocol.HTTP_2)
                      .code(501)
                      .message("")
                      .body(ResponseBody.create(null, "{\"error\":\"not implemented\"}"))
                      .build();
              return Calls.response(Response.error(raw501.body(), raw501));
            });

    new BatchUploadTask(client, BACKO, secondBatch, 0).run();

    ArgumentCaptor<Throwable> secondFailure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(second), secondFailure.capture());
    RudderHttpException err501 = (RudderHttpException) secondFailure.getValue();
    assertThat(err501.getStatusCode()).isEqualTo(501);
    assertThat(err501.getStatusText()).isEqualTo("Not Implemented");
    assertThat(err501.getReason()).isEqualTo("not implemented");
  }

  @Test
  public void schedulesBackgroundRetryWhenRetryAfterExceedsCycleBudget() throws Exception {
    ExecutorService realExecutor = Executors.newSingleThreadExecutor();
    AnalyticsClient client =
        new AnalyticsClient(
            new LinkedBlockingQueue<Message>(),
            null,
            rudderService,
            50,
            TimeUnit.HOURS.toMillis(1),
            2,
            MAX_BATCH_SIZE,
            log,
            threadFactory,
            realExecutor,
            httpExecutor,
            Collections.singletonList(callback),
            isShutDown);
    try {
      TrackMessage trackMessage = TrackMessage.builder("foo").userId("bar").build();
      Batch batch = batchFor(trackMessage);
      okhttp3.Request fakeReq =
          new okhttp3.Request.Builder().url("https://dataplane.example.com/v1/batch").build();
      okhttp3.Response raw429 =
          new okhttp3.Response.Builder()
              .request(fakeReq)
              .protocol(okhttp3.Protocol.HTTP_1_1)
              .code(429)
              .message("Too Many Requests")
              .header("Retry-After", "1")
              .body(ResponseBody.create(null, "{\"error\":\"rate limited\"}"))
              .build();
      Response<ResponseBody> successResponse = Response.success(200, response);

      when(rudderService.upload(null, batch))
          .thenReturn(Calls.response(Response.error(raw429.body(), raw429)))
          .thenReturn(Calls.response(successResponse));

      // Budget (50ms) is shorter than Retry-After (1000ms): first task returns quickly
      // and schedules the background retry instead of discarding the batch.
      long startNanos = System.nanoTime();
      new BatchUploadTask(client, BACKO, batch, 2, 50).run();
      long firstCycleMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
      assertThat(firstCycleMillis).isLessThan(500L);

      verify(callback, timeout(3000)).success(trackMessage);
      verify(callback, never()).failure(eq(trackMessage), any(Throwable.class));
      verify(rudderService, times(2)).upload(null, batch);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void cancelsInFlightHttpCallWhenCycleBudgetExpires() throws Exception {
    AnalyticsClient client = newClient();
    try {
      TrackMessage trackMessage = TrackMessage.builder("slow").userId("bar").build();
      Batch batch = batchFor(trackMessage);
      final java.util.concurrent.CountDownLatch canceled = new java.util.concurrent.CountDownLatch(1);

      Call<ResponseBody> stallingCall =
          new Call<ResponseBody>() {
            private volatile boolean isCanceled;

            @Override
            public Response<ResponseBody> execute() throws IOException {
              try {
                canceled.await(5, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              throw new IOException("Canceled");
            }

            @Override
            public void enqueue(retrofit2.Callback<ResponseBody> cb) {}

            @Override
            public boolean isExecuted() {
              return false;
            }

            @Override
            public void cancel() {
              isCanceled = true;
              canceled.countDown();
            }

            @Override
            public boolean isCanceled() {
              return isCanceled;
            }

            @Override
            public Call<ResponseBody> clone() {
              return this;
            }

            @Override
            public okhttp3.Request request() {
              return new okhttp3.Request.Builder().url("https://dataplane.example.com/v1/batch").build();
            }

            @Override
            public okio.Timeout timeout() {
              return okio.Timeout.NONE;
            }
          };

      when(rudderService.upload(null, batch)).thenReturn(stallingCall);

      long startNanos = System.nanoTime();
      new BatchUploadTask(client, BACKO, batch, 0, 100).run();
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertThat(elapsedMillis).isLessThan(1500L);
      assertThat(stallingCall.isCanceled()).isTrue();
      verify(callback).failure(eq(trackMessage), any(IOException.class));
    } finally {
      client.shutdown();
    }
  }
/*
  *
   * **********************************************************************************************
   * Test cases for Size check
   * *********************************************************************************************


  * Individual Size check happy path regular chars
 */
@Test
  public void checkForIndividualMessageSizeLessThanLimit() {
    AnalyticsClient client = newClient();
    int msgSize = 1024 * 31; // 31KB
    int sizeLimit = MAX_MSG_SIZE; // 32KB = 32768
    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property1", generateDataOfSize(msgSize));

    TrackMessage bigMessage =
            TrackMessage.builder("Event").userId("jorgen25").properties(properties).build();
    client.enqueue(bigMessage);

    int msgActualSize = client.messageSizeInBytes(bigMessage);
    assertThat(msgActualSize).isLessThanOrEqualTo(sizeLimit);
  }

  @Test
  public void oversizedMessageDoesNotInterruptSubsequentEnqueue() throws InterruptedException {
    AnalyticsClient client = newClient();
    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property1", generateDataOfSize(1024 * 33));
    TrackMessage oversized =
        TrackMessage.builder("Oversized").userId("foo").properties(properties).build();
    TrackMessage valid = TrackMessage.builder("Valid").userId("foo").build();
    Mockito.doThrow(new IllegalStateException("callback error"))
        .when(callback)
        .failure(eq(oversized), any(IllegalArgumentException.class));

    try {
      client.enqueue(oversized);
      client.enqueue(valid);

      assertThat(Thread.currentThread().isInterrupted()).isFalse();
      verify(messageQueue, never()).put(oversized);
      verify(messageQueue).put(valid);
      ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
      verify(callback).failure(eq(oversized), failure.capture());
      assertThat(failure.getValue())
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("32768 bytes");
    } finally {
      Thread.interrupted();
      client.shutdown();
    }
  }

  @Test
  public void enqueuePreservesRealInterruption() {
    AnalyticsClient client = newClient();
    TrackMessage message = TrackMessage.builder("Valid").userId("foo").build();

    try {
      Thread.currentThread().interrupt();
      client.enqueue(message);

      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
      client.shutdown();
    }
  }

 /* * Individual Size check sad path regular chars (over the limit)*/
  @Test
  public void checkForIndividualMessageSizeOverLimit() {
    AnalyticsClient client = newClient();
    int msgSize = MAX_MSG_SIZE + 1; // BARELY over the limit
    int sizeLimit = MAX_MSG_SIZE; // 32KB = 32768
    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property1", generateDataOfSize(msgSize));

    TrackMessage bigMessage =
            TrackMessage.builder("Event").userId("jorgen25").properties(properties).build();
    client.enqueue(bigMessage);

    int msgActualSize = client.messageSizeInBytes(bigMessage);
    assertThat(msgActualSize).isGreaterThan(sizeLimit);
  }

//  * Individual Size check happy path special chars
  @Test
  public void checkForIndividualMessageSizeSpecialCharsLessThanLimit() {
    AnalyticsClient client = newClient();
    int msgSize = MAX_MSG_SIZE; // 32KB
    int sizeLimit = MAX_MSG_SIZE; // 32KB = 32768

    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property1", generateDataOfSizeSpecialChars(msgSize, true));

    TrackMessage bigMessage =
            TrackMessage.builder("Event").userId("jorgen25").properties(properties).build();
    client.enqueue(bigMessage);

    int msgActualSize = client.messageSizeInBytes(bigMessage);
    assertThat(msgActualSize).isLessThanOrEqualTo(sizeLimit);
  }

//  * Individual Size check sad path special chars (over the limit)
  @Test
  public void checkForIndividualMessageSizeSpecialCharsAboveLimit() {
    AnalyticsClient client = newClient();
    int msgSize = MAX_MSG_SIZE; // 32KB
    int sizeLimit = MAX_MSG_SIZE; // 32KB = 32768
    Map<String, String> properties = new HashMap<String, String>();

    properties.put("property1", generateDataOfSizeSpecialChars(msgSize, false));

    TrackMessage bigMessage =
            TrackMessage.builder("Event").userId("jorgen25").properties(properties).build();
    client.enqueue(bigMessage);

    int msgActualSize = client.messageSizeInBytes(bigMessage);
    assertThat(msgActualSize).isGreaterThan(sizeLimit);
  }

  /**
   * *****************************************************************************************************************
   * Test cases for enqueue modified logic
   * ***************************************************************************************************************
*/
  @Test
  public void enqueueVerifyPoisonIsNotCheckedForSize() throws InterruptedException {
    AnalyticsClient clientSpy = spy(newClient());

    clientSpy.enqueue(POISON);
    verify(messageQueue).put(POISON);
    verify(clientSpy, never()).messageSizeInBytes(POISON);
  }

  @Test
  public void enqueueVerifyStopIsNotCheckedForSize() throws InterruptedException {
    AnalyticsClient clientSpy = spy(newClient());

    clientSpy.enqueue(STOP);
    verify(messageQueue).put(STOP);
    verify(clientSpy, never()).messageSizeInBytes(STOP);
  }

  @Test
  public void enqueueVerifyRegularMessageIsEnqueuedAndCheckedForSize(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient clientSpy = spy(newClient());

    Message message = builder.get().userId("jorgen25").build();
    clientSpy.enqueue(message);
    verify(messageQueue).put(message);
    verify(clientSpy, times(1)).messageSizeInBytes(message);
  }

  /**
   * This test case was to prove the limit in batch is not being respected so will probably delete
   * it later NOTE: Used to be a test case created to prove huge messages above the limit are still
   * being submitted in batch modified it to prove they are not anymore after changing logic in
   * analyticsClient
   *
   * @param builder
   * @throws InterruptedException
   **/

  @Test
  public void enqueueSingleMessageAboveLimitWhenNotShutdown(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient client = newClient();

    // Message is above batch limit
    final String massData = generateDataOfSizeSpecialChars(MAX_MSG_SIZE, false);
    Map<String, String> integrationOpts = new HashMap<>();
    integrationOpts.put("massData", massData);
    Message message =
            builder.get().userId("foo").integrationOptions("someKey", integrationOpts).build();

    client.enqueue(message);

    wait(messageQueue);

    // Message is above MSG/BATCH size limit so it should not be put in queue
    verify(messageQueue, never()).put(message);
    // And since it was never in the queue, it was never submitted in batch
    verify(batchExecutor, never()).submit(any(AnalyticsClient.BatchUploadTask.class));
  }

  @Test
  public void enqueueVerifyRegularMessagesSpecialCharactersBelowLimit(MessageBuilderTest builder)
          throws InterruptedException {
    AnalyticsClient client = newClient();
    int msgSize = 1024 * 18; // 18KB

    for (int i = 0; i < 2; i++) {
      final String data = generateDataOfSizeSpecialChars(msgSize, true);
      Map<String, String> integrationOpts = new HashMap<>();
      integrationOpts.put("data", data);
      Message message =
              builder.get().userId("jorgen25").integrationOptions("someKey", integrationOpts).build();
      client.enqueue(message);
      verify(messageQueue).put(message);
    }
    client.enqueue(POISON);
    verify(messageQueue).put(POISON);

    wait(messageQueue);
    client.shutdown();
    while (!isShutDown.get()) {}

    verify(batchExecutor, times(1)).submit(any(AnalyticsClient.BatchUploadTask.class));
  }

  /**
   * ******************************************************************************************************************
   * Test cases for Batch creation logic
   * ****************************************************************************************************************


  *
   * Several messages are enqueued and then submitted in a batch
   *
   * @throws InterruptedException
   **/

  @Test
  public void submitBatchBelowThreshold() throws InterruptedException {
    AnalyticsClient client =
            new AnalyticsClient(
                    messageQueue,
                    null,
                    rudderService,
                    50,
                    TimeUnit.HOURS.toMillis(1),
                    0,
                    MAX_BATCH_SIZE * 4,
                    log,
                    threadFactory,
                    batchExecutor,
                    httpExecutor,
                    Collections.singletonList(callback),
                    isShutDown);

    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property3", generateDataOfSizeSpecialChars(MAX_MSG_SIZE, true));

    for (int i = 0; i < 15; i++) {
      TrackMessage bigMessage =
              TrackMessage.builder("Big Event").userId("jorgen25").properties(properties).build();
      client.enqueue(bigMessage);
      verify(messageQueue).put(bigMessage);
    }
    client.enqueue(POISON);
    wait(messageQueue);

    client.shutdown();
    while (!isShutDown.get()) {}
    verify(batchExecutor, times(1)).submit(any(Runnable.class));
  }

  /**
   * Enqueued several messages above threshold of 500Kbs so queue gets backpressured at some point
   * and several batches have to be created to not violate threshold
   *
   * @throws InterruptedException
   * */

  @Test
  public void submitBatchAboveThreshold() throws InterruptedException {
    AnalyticsClient client =
            new AnalyticsClient(
                    messageQueue,
                    null,
                    rudderService,
                    50,
                    TimeUnit.HOURS.toMillis(1),
                    0,
                    MAX_BATCH_SIZE * 4,
                    log,
                    threadFactory,
                    batchExecutor,
                    httpExecutor,
                    Collections.singletonList(callback),
                    isShutDown);

    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property3", generateDataOfSizeSpecialChars(MAX_MSG_SIZE, true));

    for (int i = 0; i < 100; i++) {
      TrackMessage message =
              TrackMessage.builder("Big Event").userId("jorgen25").properties(properties).build();
      client.enqueue(message);
      verify(messageQueue).put(message);
    }
    wait(messageQueue);
    client.shutdown();
    while (!isShutDown.get()) {}

    /**
     * modified from expected 8 to expected 7 times, since we removed the inner loop. The inner loop
     * was forcing to message list created from the queue to keep making batches even if its a 1
     * message batch until the message list is empty, that was forcing the code to make one last
     * batch of 1 msg in size bumping the number of times a batch would be submitted from 7 to 8
     */
    verify(batchExecutor, times(7)).submit(any(Runnable.class));
  }

  @Test
  public void submitManySmallMessagesBatchAboveThreshold() throws InterruptedException {
    AnalyticsClient client =
            new AnalyticsClient(
                    messageQueue,
                    null,
                    rudderService,
                    50,
                    TimeUnit.HOURS.toMillis(1),
                    0,
                    MAX_BATCH_SIZE * 4,
                    log,
                    threadFactory,
                    batchExecutor,
                    httpExecutor,
                    Collections.singletonList(callback),
                    isShutDown);

    Map<String, String> properties = new HashMap<String, String>();
    properties.put("property3", generateDataOfSizeSpecialChars(1024 * 8, true));

    for (int i = 0; i < 600; i++) {
      TrackMessage message =
              TrackMessage.builder("Event").userId("jorgen25").properties(properties).build();
      client.enqueue(message);
      verify(messageQueue).put(message);
    }
    wait(messageQueue);
    client.shutdown();
    while (!isShutDown.get()) {}

    verify(batchExecutor, times(19)).submit(any(Runnable.class));
  }

  @Test
  public void throwingSuccessCallbackDoesNotInvokeFailureCallback() {
    Callback throwingCallback = Mockito.mock(Callback.class);
    Callback healthyCallback = Mockito.mock(Callback.class);
    TrackMessage trackMessage = TrackMessage.builder("success-throws").userId("bar").build();
    Batch batch = batchFor(trackMessage);
    Mockito.doThrow(new IllegalStateException("boom"))
        .when(throwingCallback)
        .success(trackMessage);

    AnalyticsClient client =
        new AnalyticsClient(
            messageQueue,
            null,
            rudderService,
            50,
            TimeUnit.HOURS.toMillis(1),
            1,
            MAX_BATCH_SIZE,
            log,
            threadFactory,
            batchExecutor,
            httpExecutor,
            Arrays.asList(throwingCallback, healthyCallback),
            isShutDown);
    try {
      when(rudderService.upload(null, batch)).thenReturn(Calls.response(response));

      new BatchUploadTask(client, BACKO, batch, 1).run();

      verify(throwingCallback).success(trackMessage);
      verify(throwingCallback, never()).failure(any(Message.class), any(Throwable.class));
      verify(healthyCallback).success(trackMessage);
      verify(healthyCallback, never()).failure(any(Message.class), any(Throwable.class));
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void lateWakeFromBackoffSchedulesRemainingAttemptInNewCycle() throws Exception {
    AtomicInteger submissions = new AtomicInteger();
    ExecutorService realNetworkExecutor =
        new java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<Runnable>(),
            runnable -> new Thread(runnable, "next-cycle")) {
          @Override
          public void execute(Runnable command) {
            submissions.incrementAndGet();
            super.execute(command);
          }
        };
    AnalyticsClient client =
        new AnalyticsClient(
            messageQueue,
            null,
            rudderService,
            50,
            TimeUnit.HOURS.toMillis(1),
            1,
            MAX_BATCH_SIZE,
            log,
            threadFactory,
            realNetworkExecutor,
            httpExecutor,
            Collections.singletonList(callback),
            isShutDown);
    try {
      TrackMessage trackMessage = TrackMessage.builder("late-wake").userId("bar").build();
      Batch batch = batchFor(trackMessage);
      java.util.List<String> attemptThreads =
          java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
      when(rudderService.upload(null, batch))
          .thenAnswer(
              invocation -> {
                attemptThreads.add(Thread.currentThread().getName());
                if (attemptThreads.size() == 1) {
                  return Calls.response(
                      Response.error(503, ResponseBody.create(null, "{\"error\":\"busy\"}")));
                }
                return Calls.response(response);
              });

      // The backoff (50 ms) fits in the cycle (500 ms), but the thread wakes after the deadline.
      Backo tightBacko = Backo.builder().base(TimeUnit.MILLISECONDS, 50).factor(1).build();
      AtomicInteger sleeps = new AtomicInteger();
      String testThreadName = Thread.currentThread().getName();
      Thread.currentThread().setName("first-cycle");
      try {
        new BatchUploadTask(client, tightBacko, batch, 1, 500) {
          @Override
          void sleep(long millis) throws InterruptedException {
            sleeps.incrementAndGet();
            Thread.sleep(millis + 600);
          }
        }.run();
      } finally {
        Thread.currentThread().setName(testThreadName);
      }

      verify(callback, timeout(2000)).success(trackMessage);
      verify(callback, never()).failure(any(Message.class), any(Throwable.class));
      assertThat(sleeps.get()).isEqualTo(1);
      assertThat(submissions.get()).isEqualTo(1);
      assertThat(attemptThreads).containsExactly("first-cycle", "next-cycle");
    } finally {
      client.shutdown();
      realNetworkExecutor.shutdownNow();
    }
  }

  @Test
  public void retryAfterPauseDefersTheNextBatchOfTheSameClient() throws Exception {
    ExecutorService realExecutor = Executors.newSingleThreadExecutor();
    AnalyticsClient client = newClientWithExecutor(realExecutor, 2);
    try {
      TrackMessage first = TrackMessage.builder("first").userId("bar").build();
      TrackMessage second = TrackMessage.builder("second").userId("bar").build();
      Batch firstBatch = batchFor(first);
      Batch secondBatch = batchFor(second);
      java.util.concurrent.atomic.AtomicLong secondSentNanos =
          new java.util.concurrent.atomic.AtomicLong();
      when(rudderService.upload(null, firstBatch))
          .thenReturn(Calls.response(rateLimited("1")))
          .thenReturn(Calls.response(Response.success(200, response)));
      when(rudderService.upload(null, secondBatch))
          .thenAnswer(
              invocation -> {
                secondSentNanos.compareAndSet(0L, System.nanoTime());
                return Calls.response(Response.success(200, response));
              });

      long startNanos = System.nanoTime();
      // Retry-After (1 s) is longer than each cycle (50 ms): both tasks return at once.
      new BatchUploadTask(client, BACKO, firstBatch, 2, 50).run();
      new BatchUploadTask(client, BACKO, secondBatch, 2, 50).run();
      assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos))
          .isLessThan(500L);
      verify(rudderService, never()).upload(null, secondBatch);

      verify(callback, timeout(3000)).success(first);
      verify(callback, timeout(3000)).success(second);
      verify(callback, never()).failure(any(Message.class), any(Throwable.class));
      verify(rudderService, times(1)).upload(null, secondBatch);
      assertThat(TimeUnit.NANOSECONDS.toMillis(secondSentNanos.get() - startNanos))
          .isGreaterThanOrEqualTo(900L);
    } finally {
      client.shutdown();
      realExecutor.shutdownNow();
    }
  }

  @Test
  public void retryAfterPauseInsideTheCycleDelaysTheNextBatch() throws Exception {
    AnalyticsClient client = newClient();
    try {
      TrackMessage first = TrackMessage.builder("first").userId("bar").build();
      TrackMessage second = TrackMessage.builder("second").userId("bar").build();
      Batch firstBatch = batchFor(first);
      Batch secondBatch = batchFor(second);
      when(rudderService.upload(null, firstBatch)).thenReturn(Calls.response(rateLimited("1")));
      when(rudderService.upload(null, secondBatch))
          .thenReturn(Calls.response(Response.success(200, response)));

      // The first batch has no retries left. Its 429 still pauses the client.
      new BatchUploadTask(client, BACKO, firstBatch, 0, 5000).run();
      verify(callback).failure(eq(first), any(RudderHttpException.class));

      long startNanos = System.nanoTime();
      new BatchUploadTask(client, BACKO, secondBatch, 0, 5000).run();
      assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos))
          .isGreaterThanOrEqualTo(800L);
      verify(callback).success(second);
    } finally {
      client.shutdown();
    }
  }

  @Test
  public void shutdownReportsRateLimitForBatchHeldByPause() throws Exception {
    AnalyticsClient client = newClient();
    TrackMessage first = TrackMessage.builder("first").userId("bar").build();
    TrackMessage second = TrackMessage.builder("second").userId("bar").build();
    Batch firstBatch = batchFor(first);
    Batch secondBatch = batchFor(second);
    when(rudderService.upload(null, firstBatch)).thenReturn(Calls.response(rateLimited("60")));

    new BatchUploadTask(client, BACKO, firstBatch, 2, 50).run();
    new BatchUploadTask(client, BACKO, secondBatch, 2, 50).run();
    client.shutdown();

    verify(rudderService, never()).upload(null, secondBatch);
    ArgumentCaptor<Throwable> secondFailure = ArgumentCaptor.forClass(Throwable.class);
    verify(callback).failure(eq(second), secondFailure.capture());
    RudderHttpException error = (RudderHttpException) secondFailure.getValue();
    assertThat(error.getStatusCode()).isEqualTo(429);
    assertThat(error.getReason()).isEqualTo("slow down");
    assertThat(error.getMessage()).startsWith("Delivery paused by rate limiting after 0 attempts");
    verify(callback).failure(eq(first), any(RudderHttpException.class));
  }

  @Test
  public void uploadTaskStopsWaitingForCallThatIgnoresCancellation() throws Exception {
    AnalyticsClient client = newClient();
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    ResponseBody lateBody = Mockito.mock(ResponseBody.class);
    try {
      TrackMessage trackMessage = TrackMessage.builder("dns").userId("bar").build();
      Batch batch = batchFor(trackMessage);
      AtomicBoolean canceled = new AtomicBoolean();
      // Like a blocked DNS lookup: cancel() does not unblock execute().
      Call<ResponseBody> blockedCall =
          new Call<ResponseBody>() {
            @Override
            public Response<ResponseBody> execute() {
              try {
                release.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return Response.success(200, lateBody);
            }

            @Override
            public void enqueue(retrofit2.Callback<ResponseBody> cb) {}

            @Override
            public boolean isExecuted() {
              return false;
            }

            @Override
            public void cancel() {
              canceled.set(true);
            }

            @Override
            public boolean isCanceled() {
              return canceled.get();
            }

            @Override
            public Call<ResponseBody> clone() {
              return this;
            }

            @Override
            public okhttp3.Request request() {
              return new okhttp3.Request.Builder()
                  .url("https://dataplane.example.com/v1/batch")
                  .build();
            }

            @Override
            public okio.Timeout timeout() {
              return okio.Timeout.NONE;
            }
          };
      when(rudderService.upload(null, batch)).thenReturn(blockedCall);

      long startNanos = System.nanoTime();
      new BatchUploadTask(client, BACKO, batch, 0, 100).run();
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertThat(elapsedMillis)
          .isLessThan(1100L);
      assertThat(canceled.get()).isTrue();
      ArgumentCaptor<Throwable> failure = ArgumentCaptor.forClass(Throwable.class);
      verify(callback).failure(eq(trackMessage), failure.capture());
      assertThat(failure.getValue()).isInstanceOf(IOException.class);
      assertThat(failure.getValue().getCause()).isInstanceOf(java.io.InterruptedIOException.class);

      // The late success belongs to nobody: its body is closed and no callback runs.
      release.countDown();
      verify(lateBody, timeout(2000)).close();
      verify(callback, never()).success(any(Message.class));
    } finally {
      release.countDown();
      client.shutdown();
    }
  }

  private AnalyticsClient newClientWithExecutor(ExecutorService executor, int retries) {
    return new AnalyticsClient(
        new LinkedBlockingQueue<Message>(),
        null,
        rudderService,
        50,
        TimeUnit.HOURS.toMillis(1),
        retries,
        MAX_BATCH_SIZE,
        log,
        threadFactory,
        executor,
        httpExecutor,
        Collections.singletonList(callback),
        isShutDown);
  }

  private static Response<ResponseBody> rateLimited(String retryAfter) {
    okhttp3.Request request =
        new okhttp3.Request.Builder().url("https://dataplane.example.com/v1/batch").build();
    okhttp3.Response raw =
        new okhttp3.Response.Builder()
            .request(request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(429)
            .message("Too Many Requests")
            .header("Retry-After", retryAfter)
            .body(ResponseBody.create(null, "{\"error\":\"slow down\"}"))
            .build();
    return Response.error(raw.body(), raw);
  }
}
