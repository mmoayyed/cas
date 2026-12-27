---
layout: default
title: CAS - JDBC Drivers
description: "JDBC drivers and the Hibernate or EclipseLink providers available to CAS features that use relational databases."
category: Configuration
---
{% include variables.html %}

# JDBC Drivers

CAS features that keep data in a relational database do not bring JDBC drivers with them, so a deployment
only carries the driver of the database it uses. Include the JDBC driver of your database in the WAR Overlay,
or include the following module, which brings drivers for HSQLDB, H2, PostgreSQL, MySQL, MariaDB, Microsoft SQL Server,
Oracle and YugabyteDB along with the Hibernate dialects of other databases:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-jdbc-drivers" %}

<div class="alert alert-info">:information_source: <strong>Note</strong><p>
Features that are not configured with a database URL default to an in-memory HSQLDB database, whose driver is
also not included by default.</p></div>

## JPA Implementations
                     
The following JPA implementations are provided by CAS. In most cases, the indicated modules do not need
to be included in a CAS build and the implementation would be automatically chosen by the feature module.
The details below are listed for reference and may be of use in advanced scenarios where development may be required.

### Hibernate

[Hibernate ORM](https://github.com/hibernate/hibernate-orm) is an object–relational mapping tool for the Java programming 
language. It provides a framework for mapping an object-oriented domain model to a relational database.

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-jpa-hibernate" %}

### EclipseLink

[EclipseLink](https://projects.eclipse.org/projects/ee4j.eclipselink) is the open source Eclipse Persistence Services Project from the 
Eclipse Foundation. The software provides an extensible framework that allows 
Java developers to interact with various data services, including databases, 
web services, Object XML mapping, and enterprise information systems.

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-jpa-eclipselink" %}

## Database Support

The module above brings drivers for the following databases.
Drivers of other databases need to be added to the build configuration.

{% include_cached {{ version }}/hibernate-configuration.md %}

### H2
    
Available drivers are:

1. `org.h2.Driver`

| Dialects                          |
|-----------------------------------|
| `org.hibernate.dialect.H2Dialect` |

### HSQLDB

Available drivers are:

1. `org.hsqldb.jdbcDriver`

| Dialects                            |
|-------------------------------------|
| `org.hibernate.dialect.HSQLDialect` |

### Oracle

Available drivers are:

1. `oracle.jdbc.driver.OracleDriver`

| Dialects                              |
|---------------------------------------|
| `org.hibernate.dialect.OracleDialect` |


### MYSQL

Available drivers are:

1. `com.mysql.jdbc.Driver`
2. `com.mysql.cj.jdbc.Driver`

| Dialects                                     |
|----------------------------------------------|
| `org.hibernate.dialect.MySQLDialect`         |

### PostgreSQL

Available drivers are:

1. `org.postgresql.Driver`

| Dialects                                  |
|-------------------------------------------|
| `org.hibernate.dialect.PostgreSQLDialect` |

### MariaDB

Available drivers are:

1. `org.mariadb.jdbc.Driver`

| Dialects                                  |
|-------------------------------------------|
| `org.hibernate.dialect.MariaDBDialect`    |

### Microsoft SQL Server 

Available drivers are:

1. `net.sourceforge.jtds.jdbc.Driver`
2. `com.microsoft.sqlserver.jdbc.SQLServerDriver`

| Dialects                                     |
|----------------------------------------------|
| `org.hibernate.dialect.SQLServerDialect`     |
