# Changelog

## [3.1.9](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.8...v3.1.9) (2026-12-18)


### Miscellaneous

* add loopback http integration tests ([#195](https://github.com/rudderlabs/rudder-sdk-java/issues/195)) ([09bfbf0](https://github.com/rudderlabs/rudder-sdk-java/commit/09bfbf0d7a053faa79a075814d4d7d54559680e4))
* generate JaCoCo XML reports for SonarCloud import (SDK-7509) ([#193](https://github.com/rudderlabs/rudder-sdk-java/issues/193)) ([1d1d87d](https://github.com/rudderlabs/rudder-sdk-java/commit/1d1d87ddbe78cdad2bcc1afa08983aa68ffc3381))
* run build and sonarcloud analysis on master pushes ([#191](https://github.com/rudderlabs/rudder-sdk-java/issues/191)) ([40b652d](https://github.com/rudderlabs/rudder-sdk-java/commit/40b652d1eb6a1e49ece10ccd4bba2ffb6a755a3c))
* run tests on jdk 11 and 21 ([#197](https://github.com/rudderlabs/rudder-sdk-java/issues/197)) ([214120e](https://github.com/rudderlabs/rudder-sdk-java/commit/214120ec0e9fca69cf17ee19b9c432d5741a8b8b))

## [3.1.8](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.7...v3.1.8) (2026-11-27)


### Bug Fixes

* avoid interrupting callers when rejecting oversized messages ([#183](https://github.com/rudderlabs/rudder-sdk-java/issues/183)) ([ebf54b3](https://github.com/rudderlabs/rudder-sdk-java/commit/ebf54b391b4386a7ac960f8f1fd0c2505304e940))
* **deps:** update guava to patched version ([#182](https://github.com/rudderlabs/rudder-sdk-java/issues/182)) ([75631e3](https://github.com/rudderlabs/rudder-sdk-java/commit/75631e3f21ef378e53dd2bbe8cefd9586dc7df06))
* notify callbacks when rejecting oversized messages ([#186](https://github.com/rudderlabs/rudder-sdk-java/issues/186)) ([d72f811](https://github.com/rudderlabs/rudder-sdk-java/commit/d72f811be083ad95b822040e3f0d129bc0a0bb52))


### Miscellaneous

* **deps:** apply security-first dependabot policy ([#173](https://github.com/rudderlabs/rudder-sdk-java/issues/173)) ([33e6c96](https://github.com/rudderlabs/rudder-sdk-java/commit/33e6c96364da1b468af6630a5f80295f36637182))
* enforce a minimum unit test coverage ([#184](https://github.com/rudderlabs/rudder-sdk-java/issues/184)) ([5e2ebf1](https://github.com/rudderlabs/rudder-sdk-java/commit/5e2ebf18e6e6eadad57e02e9e7ec7d4c9371cfe2))
* move the PR title check to check-pr-title v2.0.3 ([#175](https://github.com/rudderlabs/rudder-sdk-java/issues/175)) ([f068ce5](https://github.com/rudderlabs/rudder-sdk-java/commit/f068ce53bebba9b4c7aa9fe0bfa7d39828a62bd4))
* run full live e2e on release prs ([#179](https://github.com/rudderlabs/rudder-sdk-java/issues/179)) ([560e1ea](https://github.com/rudderlabs/rudder-sdk-java/commit/560e1ea506b85c35582014eba275122cd9d8af1a))
* update e2e action pin ([#185](https://github.com/rudderlabs/rudder-sdk-java/issues/185)) ([1bb3cf6](https://github.com/rudderlabs/rudder-sdk-java/commit/1bb3cf6525889f64ccdb70a6fe50f26fdb8e9820))
* validate the exact published java package ([#176](https://github.com/rudderlabs/rudder-sdk-java/issues/176)) ([8257fba](https://github.com/rudderlabs/rudder-sdk-java/commit/8257fba8e99ad9323fdb1ba9c87cad593c89990c))
* verify published e2e with per-run cleanup ([#178](https://github.com/rudderlabs/rudder-sdk-java/issues/178)) ([ede1e03](https://github.com/rudderlabs/rudder-sdk-java/commit/ede1e03d47d5a493ae024e665db7d8a374547408))

## [3.1.7](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.6...v3.1.7) (2026-09-11)


### Miscellaneous

* apply security best practices from step security ([#163](https://github.com/rudderlabs/rudder-sdk-java/issues/163)) ([605bd4a](https://github.com/rudderlabs/rudder-sdk-java/commit/605bd4a5fdeb37c86e1bb0de2eb47fad3223e4c1))
* switch branding images to CDN URLs ([#170](https://github.com/rudderlabs/rudder-sdk-java/issues/170)) ([d1a5dd1](https://github.com/rudderlabs/rudder-sdk-java/commit/d1a5dd1c4b841c1fb6fac0b8a9391a1c9ac3ece2))
* update codeowners ([#166](https://github.com/rudderlabs/rudder-sdk-java/issues/166)) ([f87f2ec](https://github.com/rudderlabs/rudder-sdk-java/commit/f87f2ec2ebd1c89f71edeb35b6ffc502e762f181))

## [3.1.6](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.5...v3.1.6) (2026-08-28)


### Bug Fixes

* sdk-5293 preserve java sdk delivery semantics ([#149](https://github.com/rudderlabs/rudder-sdk-java/issues/149)) ([c440953](https://github.com/rudderlabs/rudder-sdk-java/commit/c440953d61958720c5e870831e8d8e5864f2c099))
* sdk-5367 increase maven central publication timeout ([#165](https://github.com/rudderlabs/rudder-sdk-java/issues/165)) ([e1ae054](https://github.com/rudderlabs/rudder-sdk-java/commit/e1ae0546b7c24a84aaa562aec8a3b097c532a567))

## [3.1.5](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.4...v3.1.5) (2026-08-27)


### Bug Fixes

* sdk-5363 remove obsolete sonar configuration comments ([#162](https://github.com/rudderlabs/rudder-sdk-java/issues/162)) ([fb0c365](https://github.com/rudderlabs/rudder-sdk-java/commit/fb0c365ec85d483e32f3d817624e488246527ec1))


### Miscellaneous

* add new branding images to readme ([#161](https://github.com/rudderlabs/rudder-sdk-java/issues/161)) ([331a4ca](https://github.com/rudderlabs/rudder-sdk-java/commit/331a4ca0a14ae57d1d3f2d489f1f7dcba8b2979d))
* **deps:** bump actions/checkout to 7.0.1 ([#141](https://github.com/rudderlabs/rudder-sdk-java/issues/141)) ([c9ff1c1](https://github.com/rudderlabs/rudder-sdk-java/commit/c9ff1c1d1d3bf0e79dbf20ada46b75901c305523))
* **deps:** bump assertj-core to 3.27.7 ([#140](https://github.com/rudderlabs/rudder-sdk-java/issues/140)) ([e7e6d2d](https://github.com/rudderlabs/rudder-sdk-java/commit/e7e6d2d9c48748395e8305150eea651d815c1541))
* **deps:** bump org.apache.maven.plugins:maven-pmd-plugin from 3.21.0 to 3.28.0 ([#127](https://github.com/rudderlabs/rudder-sdk-java/issues/127)) ([4ce47ca](https://github.com/rudderlabs/rudder-sdk-java/commit/4ce47cab33a13b91f87f535118e69634e186b8e6))
* **deps:** bump org.apache.maven.plugins:maven-surefire-plugin from 2.22.2 to 3.5.4 ([#126](https://github.com/rudderlabs/rudder-sdk-java/issues/126)) ([26f009d](https://github.com/rudderlabs/rudder-sdk-java/commit/26f009de93f557f3ef8d61e5eb0564d467464891))
* **deps:** bump rudderlabs/github-action-check-pr-title from 1.0.7 to 1.0.11 ([#104](https://github.com/rudderlabs/rudder-sdk-java/issues/104)) ([1a522b2](https://github.com/rudderlabs/rudder-sdk-java/commit/1a522b298103e30cb6d3ef1f7c9aa1b4440fd0e2))
* sdk-5334 notify slack of github releases ([#152](https://github.com/rudderlabs/rudder-sdk-java/issues/152)) ([cf08002](https://github.com/rudderlabs/rudder-sdk-java/commit/cf08002ca7e3fab2f38d1dcbb868825580705f34))
* sdk-5337 automate maven central publishing ([#154](https://github.com/rudderlabs/rudder-sdk-java/issues/154)) ([c9202b8](https://github.com/rudderlabs/rudder-sdk-java/commit/c9202b8aa953ce23401f0570f289746886cba9c7))

## [3.1.4](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.3...v3.1.4) (2026-08-20)


### Bug Fixes

* sdk-4992 migrate maven publishing to central portal ([405a1dc](https://github.com/rudderlabs/rudder-sdk-java/commit/405a1dc2ca20218a460e7c549b099de98e33fd87))

## [3.1.3](https://github.com/rudderlabs/rudder-sdk-java/compare/v3.1.2...v3.1.3) (2026-07-17)


### Miscellaneous

* add DeepWiki badge to README.md ([#134](https://github.com/rudderlabs/rudder-sdk-java/issues/134)) ([3b11c8c](https://github.com/rudderlabs/rudder-sdk-java/commit/3b11c8cfe3e1f9c9df739fdd89d95ea204963024))
* apply security best practices from step security ([d505ac2](https://github.com/rudderlabs/rudder-sdk-java/commit/d505ac2e98a06c34d6e5d24dfa28d9d7ccf022af))
* apply security best practices from step security ([#133](https://github.com/rudderlabs/rudder-sdk-java/issues/133)) ([ed57028](https://github.com/rudderlabs/rudder-sdk-java/commit/ed57028d20f9f68135a4bfde8290dfe45b385071))
* pull develop into master ([1400272](https://github.com/rudderlabs/rudder-sdk-java/commit/14002722dc6b96732d56a72e63bb4c83c9e0499a))
* remove dead build scripts containing supply-chain vulnerability ([#137](https://github.com/rudderlabs/rudder-sdk-java/issues/137)) ([1be0a0f](https://github.com/rudderlabs/rudder-sdk-java/commit/1be0a0f44a72ffacb9963e4b9c6031b38c9a22dc))
* sdk-4992 migrate java sdk to release-please ([47ffdfe](https://github.com/rudderlabs/rudder-sdk-java/commit/47ffdfe24a122b51276bd44ebc5570dbb31cba6e))
* sdk-4992 migrate java sdk to release-please ([42e690b](https://github.com/rudderlabs/rudder-sdk-java/commit/42e690bf465bc8f62167da0c0eba74e77b983d79))
* **vuln:** pin and bump action refs (SEC-171) ([#135](https://github.com/rudderlabs/rudder-sdk-java/issues/135)) ([179e53a](https://github.com/rudderlabs/rudder-sdk-java/commit/179e53ae945ccc898c716d99d402125bf3b08fa1))
* **vuln:** scope workflow permissions to least privilege (SEC-167) ([5ca7fb6](https://github.com/rudderlabs/rudder-sdk-java/commit/5ca7fb6ab078feed3041e16c6864fdf63adee344))
* **vuln:** scope workflow permissions to least privilege (SEC-167) ([a956034](https://github.com/rudderlabs/rudder-sdk-java/commit/a95603459eb29d072a7fde3d7e0ed9fd85fe4685))
* **vuln:** zizmor --fix=all findings (SEC-199) ([b240026](https://github.com/rudderlabs/rudder-sdk-java/commit/b240026bda4d3691313aa68b0fa26651bdad0ee8))
* **vuln:** zizmor --fix=all findings (SEC-199) ([db44a71](https://github.com/rudderlabs/rudder-sdk-java/commit/db44a714e77c352905557e00431677f4cc59b9c3))

## Version 3.1.2 (August 1, 2024)
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/113) Release all Java modules with version 3.1.2

## Version 3.1.0 (December 14, 2023)
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/86) Update Java to the latest version
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/83) Improve links in Rudderstack documentation

## Version 3.0.0 (January 9, 2023)
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/43) Add CI feature
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/41) Add support for channel object in individual payload
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Add library info into the context object at each individual message
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/45) Introduce setDataPlaneUrl and mark endPoint as deprecated
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/44) Added tier blocking sample code
- [Breaking change](https://github.com/rudderlabs/rudder-sdk-java/pull/42) Bundle the gzip support inside the core SDK

- [Chore] Dependency upgrades
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Add option to sentAt field to be null
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Add throw interrupted exception when event exceeds 32kb to stop Thread

- [Chore] Dependency upgrades
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Batching queue to regard to api limits
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Correctly measure the size of message queue
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/38) Bugfix for TLS version error (protocol not supported error)
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/38) AnalyticsClient Looper won't start if isShutdown is true

## Version 2.0.2 (September 26, 2022)

- [Fix] Removed "v1/import" endpoint
## Version 2.0.0 (December 8, 2021)

- [Fix] Set the default retries to 3
- [Chore] Dependency upgrades


- [Fix] Fix issues around backpressure calculation

- [Fix] maintaining size state of queue

- [New] defaults queue max size to be over 500kb

**Breaking Changes:**

- RudderService now has no url path. If you're using it directly we recommend using setUploadURL

**Pull Requests Merged:**

- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/192) Allow processing of already buffered messages on shutdown
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/190) Configurable message queue size
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/189) Configurable retry count
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/183) Add functionality to set custom endpoint with host and prefix
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/178) Limit by bytes

- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/223) cli wasnt setting event fields
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/222) e2e fix - traits was defined twice in command line opts
- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/221) Require either userId or anonymousId \(aligns with other Rudderstack SDK conventions\)

- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/117): This fix gracefully retries temporary HTTP errors such as 5xx server errors. Previously such HTTP errors were not being retried.

- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/113): Allow setting `String` message and anonymous IDs. Previously only UUIDs were accepted. This is a breaking API change and might require you to update your code if you were accessing the `messageId` or `anonymousId` in a transformer or interceptor.

- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/109): Set a custom user-agent for HTTP requests. The default user agent is "analytics-java/version". This user agent is also customizable and can be override for special cases.

```java
final RudderAnalytics analytics = RudderAnalytics.builder(writeKey) //
        .userAgent("custom user agent")
        .build();
```

- [Fix](https://github.com/rudderlabs/rudder-sdk-java/pull/112): Previously the version was being sent as "analytics/version" instead of simply "version".

- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/99): Make endpoint configurable.
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/101): Allow setting a custom message ID.
- [New](https://github.com/rudderlabs/rudder-sdk-java/pull/58): Allow setting a custom timestamp.

- Fix: Previously, logging Retrofit messages could cause errors if the message contained formatting directives.

- New: Add ability to set multiple Callback instances.
- New: Add plugin API.

```java
class LoggingPlugin implements Plugin {
  @Override public void configure(RudderAnalytics.Builder builder) {
    builder.log(new Log() {
      @Override public void print(Level level, String format, Object... args) {
        System.out.println(level + ":\t" + String.format(format, args));
      }

      @Override public void print(Level level, Throwable error, String format, Object... args) {
        System.out.println(level + ":\t" + String.format(format, args));
        System.out.println(error);
      }
    });

    builder.callback(new Callback() {
      @Override public void success(Message message) {
        System.out.println("Uploaded " + message);
      }

      @Override public void failure(Message message, Throwable throwable) {
        System.out.println("Could not upload " + message);
        System.out.println(throwable);
      }
    });
  }
}

final RudderAnalytics analytics = RudderAnalytics.builder(writeKey) //
        .plugin(new LoggingPlugin())
        .build();
```

- [Fix]: Correctly format and parse dates as per ISO 8601.

- [New]: Add Page API.

- [Fix]: Force ISO 8601 format for dates.
- Use a single thread by default to upload events in the background. Clients can still set their own executor to override this behaviour.
- [New]: Add Callback API.
- [Fix]: Backpressure behaviour. Enqueuing events on a full queue will block instead of throwing an exception.
- Removed Guava dependency.
- [Internal]: Rename enums with lowercase.
