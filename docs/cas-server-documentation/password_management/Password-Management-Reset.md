---
layout: default
title: CAS - Password Management - Password Reset
description: "Self-service password reset with time-limited links sent by email or SMS, security questions and reCAPTCHA."
category: Password Management
---

{% include variables.html %}

# Password Management - Password Reset

CAS may allow users to reset their passwords voluntarily. Those who have forgotten their account password
may receive a secure link with a time-based expiration policy at their registered email address and/or phone. The link
will allow the user to provide answers to his/her pre-defined security questions, which if successfully done,
will allow the user to next reset their password and login again. You may also specify a pattern for accepted passwords. 

Password management keeps no count of wrong answers to security questions of its own. When
[authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) is turned on, wrong answers
count against the account whose password is being reset, at the client address and from every address, as failed passwords
do, whatever username the form sends along, and right answers clear those failures as a successful sign-in does.

When security questions are turned on, an account without security questions cannot reset its password this way: the
password reset error page is shown when the link is opened, and again when answers are submitted if the questions can no
longer be found (removed in the meantime, or not returned by the password management backend). Such a refusal counts
neither as a right nor as a wrong answer.

By default, after a user has successfully changed their password they will be redirected to the login screen
to enter their new password and log in. CAS can also be configured to automatically log the user in after
a successful change. This behavior can be altered via CAS settings. 
   
CAS login requests also accept a special `doChangePassword` query parameter that allows one to forcefully launch into the
password reset flow. Specifying this parameter with a value of `true` can be particularly useful in the presence
of existing single sign-on sessions when the user who already has logged in wants to change their password.
Asked for while signing in, the change is offered only when the user types the account's password in that sign-in,
and it changes that account's password, never the one of an earlier failed attempt in the same browser session; with an existing single
sign-on session, it goes through the password reset flow for the account of that session. A single sign-on session in
which one account impersonates another ([surrogate authentication](../authentication/Surrogate-Authentication.html))
cannot reset or change the password of the impersonated account, from the login or from the account profile, nor update
its security questions.

## Configuration

{% include_cached casproperties.html properties="cas.authn.pm.reset" %}

To learn more about available notification options, please [see this guide](../notifications/SMS-Messaging-Configuration.html)
or [this guide](../notifications/Sending-Email-Configuration.html). 

### reCAPTCHA Integration

Password reset attempts can be protected and integrated
with [Google reCAPTCHA](https://developers.google.com/recaptcha). This requires
the presence of reCAPTCHA settings for the basic integration and instructing
the password management flow to turn on and verify requests via reCAPTCHA.

{% include_cached casproperties.html properties="cas.authn.pm.google-recaptcha" %}

## Actuator Endpoints

The following endpoints are provided by CAS:

{% include_cached actuators.html endpoints="passwordManagement" casModule="cas-server-support-pm-webflow" %}
