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
- Default retry backoff (`1s` base, `15s` cap) and each upload retry cycle are bounded to a 45-second deadline applied across both retry waits and in-flight HTTP calls (without lengthening a shorter caller-configured OkHttp call timeout).
- When retries remain (`retries(int)`, default 3) and the next retry wait (ordinary backoff or `Retry-After`, capped at 5 minutes) exceeds the remaining cycle budget, the SDK frees the worker thread and schedules the retry in the background instead of discarding the batch. On the final attempt (when no retries remain), `Callback.failure` is invoked immediately. Each message receives one terminal `Callback.success` or `Callback.failure`.
- `analytics.flush()` enqueues a flush signal for background upload and does not wait for HTTP delivery; if the internal queue is configured with a finite `queueCapacity` and is full, `flush()` waits until queue space becomes available.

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
