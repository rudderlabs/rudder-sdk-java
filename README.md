<p align="center">
  <a href="https://rudderstack.com/">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://cdn.rudderlabs.com/brand/logo_watermark_dark.png">
      <img alt="RudderStack" width="512" src="https://cdn.rudderlabs.com/brand/logo_watermark_light.png">
    </picture>
  </a>
</p>

[![Build & Code Quality Checks](https://github.com/rudderlabs/rudder-sdk-java/actions/workflows/build-and-quality-checks.yml/badge.svg?branch=ci%2FaddCIFeatures)](https://github.com/rudderlabs/rudder-sdk-java/actions/workflows/build-and-quality-checks.yml)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/rudderlabs/rudder-sdk-java)

# What is RudderStack?

[RudderStack](https://rudderstack.com/) is a **customer data pipeline** tool for collecting, routing and processing data from
your websites, apps, cloud tools, and data warehouse.

## RudderStack's Java SDK

RudderStack’s Java SDK allows you to track your customer event data from your Java code. Once enabled, the event requests hit
the RudderStack servers. RudderStack then routes the events to the specified destination platforms as configured by you.

For detailed documentation on the Java SDK,
click [here](https://www.rudderstack.com/docs/sources/event-streams/sdks/rudderstack-java-sdk/).

## Getting Started with the RudderStack Java SDK

*Add to `pom.xml`:*

```xml

<dependency>
    <groupId>com.rudderstack.sdk.java.analytics</groupId>
    <artifactId>analytics</artifactId>
    <version>x.y.z</version>
</dependency>

```

*or if you're using Gradle:*

```bash
implementation 'com.rudderstack.sdk.java.analytics:analytics:x.y.z'
```

## Initializing ```RudderClient```

Both the write key and data plane URL are required in v4. If you are upgrading from v3, see [MIGRATION.md](MIGRATION.md).

```java 
RudderAnalytics analytics=RudderAnalytics
        .builder("<WRITE_KEY>")
        .setDataPlaneUrl("<DATA_PLANE_URL>")
        .build();
```

## Sending events

```java
Map<String, Object> map=new HashMap<>();
        map.put("name","John Marshal");
        map.put("email","john@example.com");
        analytics.enqueue(IdentifyMessage.builder()
        .userId("6754ds7d9")
        .traits(map)
        );
```

For more information on the different types of events supported by the Java SDK, refer to
our [docs](https://www.rudderstack.com/docs/sources/event-streams/sdks/rudderstack-java-sdk/).

## Maintainer documentation

See the [Java SDK release process](docs/RELEASING.md) for versioning, Maven Central publication, verification, and recovery.

## Contact Us

If you come across any issues while configuring or using this SDK, feel free to start a conversation on
our [Slack](https://resources.rudderstack.com/join-rudderstack-slack) channel. We will be happy to help you.
