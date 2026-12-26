---
layout: default
title: CAS - Custom Acceptable Usage Policy
category: Acceptable Usage Policy
---

{% include variables.html %}

# Custom Acceptable Usage Policy

Keep acceptable usage policy acceptance in your own store by registering a custom `AcceptableUsagePolicyRepository` with CAS.

If you wish to design your own storage mechanism, you may follow the below approach:

```java
package org.apereo.cas.custom;

@AutoConfiguration
@EnableConfigurationProperties(CasConfigurationProperties.class)
public class MyUsagePolicyConfiguration {

    @Bean
    public AcceptableUsagePolicyRepository acceptableUsagePolicyRepository() {
      ...
    }

}
```

The repository is asked about a user through an `AcceptableUsagePolicyRequest`, which carries the user and, during a
sign-in, the service, its application, the locale and what the sign-in remembers. It is asked both during a sign-in and
outside one, such as when an administrator looks a user up; a repository that can forget a user's acceptance should
also implement the `reset` operation.

[See this guide](../configuration/Configuration-Management-Extensions.html) to learn more about how to register configurations into the CAS runtime.
