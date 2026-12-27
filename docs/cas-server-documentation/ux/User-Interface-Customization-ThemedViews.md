---
layout: default
title: CAS - Themed Views - User Interface Customization
category: User Interface
---

{% include variables.html %}

# Themed Views - User Interface Customization

CAS can also utilize a service's associated theme to selectively choose which set of UI views will be used to generate 
the standard views (`login/casLoginView.html`, etc). This is especially useful in cases where the set of pages for a theme that are targeted
for a different type of audience are entirely different structurally that using a simple theme is not practical 
to augment the default views. In such cases, new view pages may be required.

Views associated with a particular theme by default are expected to be found at: `src/main/resources/templates/<theme-id>`. Note that CAS 
views and theme-based views may both be externalized out of the web application context, into the external paths (template
prefixes) given in CAS settings. When externalized, a theme is defined by a `<theme-id>.properties` file at the root of a
template prefix, and its views are expected in the `themes` directory of that prefix, in a directory named after the theme.
For instance, if the external path for CAS views is `/etc/cas/templates`, theme `sample` is defined by
`/etc/cas/templates/sample.properties` and its view template files are located in `/etc/cas/templates/themes/sample/`, such as
`/etc/cas/templates/themes/sample/login/casLoginView.html`. Static files in that directory are served under `/themes/sample/`,
so `/etc/cas/templates/themes/sample/css/cas.css` is the stylesheet the theme definition names as `/themes/sample/css/cas.css`.
CAS uses only defined themes: themed views whose theme has no definition are never selected.

Use letters A–Z or a–z, digits, hyphens and underscores in a theme identifier. A single dot may separate nonempty segments,
as in `campus.staff`. CAS ignores a malformed identifier and tries the next theme resolver.

If your overlay declares a named Thymeleaf protocol view as a Spring bean and CAS should select its template per theme,
declare the bean with `@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)` and have its factory return a fresh view on each call.
This gives each theme its own configured view. Shared named views keep the template name chosen by their factory.

Parsed templates are cached only for requests of the default theme. Pages rendered for any other theme are resolved
and parsed on every request, so that a template one theme overrides never reaches the requests of another theme from
the cache, and a request for a theme without its own copy of a view cannot replace the views of the default theme for
everyone.

{% include_cached casproperties.html properties="cas.view.template-" %}

## Configuration

- Add a `[theme_name].properties` placed to the root of `src/main/resources` folder. Contents of this file should match the following:

```properties
cas.standard.css.file=/themes/[theme_name]/css/cas.css
cas.standard.js.file=/js/cas.js,/themes/[theme_name]/js/cas.js
```

The scripts a theme lists replace the standard scripts of the default theme, and CAS views call functions of the core
`/js/cas.js`, for example to keep state in the browser during login and read it back. Keep `/js/cas.js` first in the
list and add the theme's own files after it; a function the theme's file declares again replaces the core one.
Clearing the browser storage on logout does not depend on these scripts.

- Clone the default set of view pages into a new directory based on the theme id (i.e. `src/main/resources/templates/<theme-id>`).
  For external views, put the theme definition at the root of the template prefix and the view pages under its `themes/<theme-id>` directory, as shown above.
- Specify the name of your theme for the service definition under the `theme` property.
