# Migrating to v4

## Data plane URL is now required

In v3, omitting `setDataPlaneUrl(...)` (or `setUploadURL(...)`) silently sent events to `https://hosted.rudderlabs.com`.

In v4:

- The default `https://hosted.rudderlabs.com` endpoint is removed.
- Calling `RudderAnalytics.builder(writeKey).build()` without configuring `setDataPlaneUrl(String)` (or `setUploadURL(String)`) throws `IllegalStateException`.
- Passing `null` or blank input to `setDataPlaneUrl(String)`, `endpoint(String)`, or `setUploadURL(String)` throws `NullPointerException`. Passing an unsupported scheme (such as `ftp://tenant.test`) or a URL rejected by `HttpUrl.parse` throws `IllegalArgumentException` at setup time instead of falling back to a default URL.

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

- Failed HTTP uploads now pass a `RudderHttpException` (a subclass of `IOException`) to `Callback.failure(Message, Throwable)`.
- `RudderHttpException` exposes `getStatusCode()`, `getStatusText()`, and `getReason()` (extracted from the server response body when available), both for non-retryable responses (such as `401 Unauthorized`) and when retries are exhausted on `429` or `5xx` responses.
- Exhausted transport retries pass an `IOException` whose cause is the underlying transport `IOException`.
- Default retry backoff is `1s` base and `15s` cap. Each upload retry cycle has a 45-second budget. The budget covers retry waits and in-flight HTTP calls. The SDK does not lengthen a shorter OkHttp call timeout that you configure.
- The upload worker waits for an in-flight call for at most the remaining budget plus 1 second. Some steps cannot be canceled, such as a blocked DNS lookup. In that case the SDK stops waiting, records a timeout for that attempt, and discards the late result. The blocked call occupies an HTTP thread until it returns. The default HTTP executor allows one additional call during that time. If all slots are occupied, the SDK treats the next upload as a retryable transport failure. When you supply a network executor, HTTP calls run on that executor.
- When retries remain (`retries(int)`, default 3) and the next retry wait (ordinary backoff or `Retry-After`, capped at 5 minutes) exceeds the remaining cycle budget, the SDK frees the worker thread and schedules the retry in the background instead of discarding the batch. On the final attempt (when no retries remain), `Callback.failure` is invoked immediately. Each message receives one terminal `Callback.success` or `Callback.failure`.
- A `429 Too Many Requests` response pauses every batch of the client for the `Retry-After` time (or the backoff time when the header is missing). A batch that would wait longer than its cycle budget is scheduled in the background. This wait does not use a retry.
- `analytics.flush()` enqueues a flush signal for background upload and returns without waiting for HTTP delivery. If the internal queue is configured with a finite `queueCapacity` and is full, `flush()` waits until queue space becomes available. The 45-second cycle and 1-second cancellation grace bound SDK-controlled retry waits and the wait for HTTP execution. Callbacks run synchronously on the batch worker. A slow callback can delay the next batch beyond that time.
- `analytics.shutdown()` cancels pending background retries. Each message in a canceled batch receives `Callback.failure` with the last failure of its batch. A batch that a `429` pause held before its first attempt receives a `RudderHttpException` with status `429`.

```java
import com.rudderstack.sdk.java.analytics.Callback;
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
