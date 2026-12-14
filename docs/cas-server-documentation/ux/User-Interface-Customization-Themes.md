---
layout: default
title: CAS - Themes - User Interface Customization
description: "Themes that give different applications their own look and feel on the CAS login pages."
category: User Interface
---

{% include variables.html %}

# Themes - User Interface Customization

With the introduction of [Service Management application](../services/Service-Management.html), deployers 
are now able to switch the themes based on different services. For example, you may want to 
have different login screens (different styles) for staff applications and student applications, or you want to show two 
layouts for day time and night time. This document could help you go through the basic settings to achieve this.

| Topic       | Description                                                           |
|-------------|-----------------------------------------------------------------------|
| Static      | [See this guide](User-Interface-Customization-Themes-Static.html).    |
| Views       | [See this guide](User-Interface-Customization-ThemedViews.html).      |
| Collections | [See this guide](User-Interface-Customization-ThemeCollections.html). |
| Groovy      | [See this guide](User-Interface-Customization-Themes-Groovy.html).    |
| REST        | [See this guide](User-Interface-Customization-Themes-REST.html).      |

## Choosing a Theme

CAS renders a page with the first of the following themes that is defined, that is, a theme with a `<theme>.properties`
definition on the classpath or at the root of a template prefix, and whose name is a plain identifier (letters, digits,
hyphens and underscores, with single dots between nonempty segments):

1. The theme the browser chose earlier with the theme request parameter, which CAS remembers in a theme cookie and in the HTTP session.
2. The theme named in the theme request header.
3. The theme of the application, from its registration in the service registry.
4. The theme of the tenant, when multitenancy is turned on.
5. The default theme.

Login pages, and account profile pages, accept the theme request parameter, named `theme` unless changed via CAS settings:
`/cas/login?theme=sample` renders that page with theme `sample` and remembers it for later requests, ahead of the
theme of the application. A name that is not a plain identifier, or that names no defined theme, is ignored and leaves the
remembered theme as it was. An empty value, as in `/cas/login?theme=`, forgets the remembered theme. The request header
carries the same name and applies to that request only.
