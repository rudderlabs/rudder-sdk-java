# Migrating to v4

## Data plane URL is now required

In v3, omitting `setDataPlaneUrl(...)` (or `setUploadURL(...)`) silently sent events to `https://hosted.rudderlabs.com`.

In v4:

- The default `https://hosted.rudderlabs.com` endpoint is removed.
- Calling `RudderAnalytics.builder(writeKey).build()` without configuring `setDataPlaneUrl(String)` (or `setUploadURL(String)`) throws `IllegalStateException`.
- For `setDataPlaneUrl(String)` and its deprecated alias `endpoint(String)`, pass an absolute HTTP or HTTPS base URL. A path prefix is allowed. Blank values, query strings, and fragments throw `IllegalArgumentException`. A null value throws `NullPointerException`.
- `setUploadURL(String)` accepts a complete HTTP or HTTPS upload URL. Null and blank values throw `NullPointerException`. A malformed URL or unsupported scheme throws `IllegalArgumentException`.

### Before (v3)

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .build();
```

### After (v4)

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setDataPlaneUrl("<DATA_PLANE_URL>")
    .build();
```

If you provide a custom full batch endpoint URL, continue using `setUploadURL(String)`:

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setUploadURL("https://your-dataplane-url.example/v1/batch")
    .build();
```

## Failed send reporting and retry behavior

### Waiting for delivery

`analytics.flush()` now waits for batches queued before the call, including uploads already in flight. One 45-second deadline covers queue admission, waiting for workers, active requests, and backoff across all those batches. Flush can finish earlier when delivery completes or when every outstanding batch has its next retry scheduled at or beyond the deadline. The client continues delivery in the background.

Call `analytics.flushWithReport()` to use the same wait and receive a read-only snapshot keyed by SDK batch sequence number. Each entry describes the latest failed attempt for one retained batch. An active first attempt has no failure to report. Use the terminal callbacks to track delivery of individual messages.

### Callbacks

- Existing `Callback.success` and `Callback.failure` handlers receive only terminal outcomes. Each message receives one terminal callback.
- Override the new default method `Callback.retrying(Message, DeliveryException)` to receive diagnostics for messages retained at flush return. A retrying report has `getKind() == RETRYING` and `isFinal() == false`. Leave resubmission to the client.
- The SDK queues retrying callbacks before returning. It waits for them only within the remaining foreground budget. A slow callback can finish later. `flushWithReport()` makes the snapshot available to the caller immediately at return. A message's terminal callback follows its retrying callback, including when a callback throws.
- `DeliveryException` extends `IOException`. It exposes the outcome kind, retry reason, HTTP attempts started, and elapsed milliseconds. Exhaustion of either retry budget produces `RETRY_EXHAUSTED` with `isFinal() == true`. For an HTTP response, `RudderHttpException` also exposes `getStatusCode()`, `getStatusText()`, and `getReason()`. The SDK reads up to 64 KiB of the response body for diagnostics. A transport failure carries its underlying cause and has no HTTP response fields.

### Retry and shutdown

- The SDK retries transport failures and HTTP `408`, `429`, and `5xx` responses. Backoff uses jitter, a 100 ms base, and a 10 s cap. The default allows three retries after the first attempt. The batch keeps the original attempt count and five-minute elapsed budget across foreground and background work. If the next attempt cannot start within the budget, the SDK reports final exhaustion.
- For a retryable response, the SDK waits for the longer of client backoff and a valid `Retry-After` delay. If the delay reaches the batch’s elapsed deadline, the batch reports final exhaustion. A `429` keeps other batches on the same client paused for the full selected delay, even after the original batch exhausts its budget. Waiting for the pause before a batch's first send consumes zero attempts.
- The upload worker caps the HTTP call timeout at the remaining worker and elapsed budgets. A shorter configured OkHttp timeout still applies. The SDK disables OkHttp connection retries so the SDK controls HTTP 408 replays. A call such as a blocked DNS lookup can outlive cancellation. Its result is discarded and its transport slot stays occupied until the call exits.
- Supplied executors run HTTP requests. Batch worker concurrency follows a bounded pool's maximum size. Cached and opaque executors use up to 32 slots. When all slots remain occupied by earlier calls, the SDK treats a new submission as a retryable transport failure.
- `analytics.shutdown()` cancels scheduled background retries. It calls `Callback.failure` for their messages on the thread calling `shutdown()`, so a slow failure handler can block the caller. If an earlier retrying callback is still running, the SDK delivers the final callback after it finishes. A batch held before its first send by a `429` pause reports that status and zero HTTP attempts.

```java
import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.DeliveryException;
import com.rudderstack.sdk.java.analytics.RudderAnalytics;
import com.rudderstack.sdk.java.analytics.RudderHttpException;
import com.rudderstack.sdk.java.analytics.messages.Message;

RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setDataPlaneUrl("<DATA_PLANE_URL>")
    .callback(new Callback() {
      @Override
      public void success(Message message) {
        // Delivery succeeded.
      }

      @Override
      public void retrying(Message message, DeliveryException failure) {
        System.err.printf("Client still owns %s after %d attempts (%s)%n",
            message.messageId(), failure.getAttempts(), failure.getRetryReason());
      }

      @Override
      public void failure(Message message, Throwable throwable) {
        if (throwable instanceof RudderHttpException) {
          RudderHttpException httpError = (RudderHttpException) throwable;
          System.err.printf(
              "Delivery failed: %d %s (%s)%n",
              httpError.getStatusCode(),
              httpError.getStatusText(),
              httpError.getReason());
        } else {
          System.err.println("Delivery failed: " + throwable.getMessage());
        }
      }
    })
    .build();
```

## Direct `RudderService.upload()` callers

`RudderService.upload(...)` is now annotated with `@Streaming`. Retrofit no longer reads a successful response body before `execute()` returns, so the HTTP call stays open until you close that body. If you call this interface directly, close the response in a `try`-with-resources block:

```java
Response<ResponseBody> response = rudderService.upload(uploadUrl, batch).execute();
try (ResponseBody body = response.isSuccessful() ? response.body() : response.errorBody()) {
  if (!response.isSuccessful()) {
    System.err.println("Upload failed: " + response.code());
  }
}
```
