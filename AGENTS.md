# Repository Guidelines

## Project Structure & Module Organization

This service is a JHipster-generated Spring Boot microservice. Place domain, REST, and configuration classes under `src/main/java`, and keep YAML/profile settings in `src/main/resources`. Docker and compose descriptors live in `src/main/docker`, while automated Gradle logic sits in `buildSrc`. Unit, integration, and Gatling simulations belong in `src/test/java`, following the existing package layout.

## Build, Test, and Development Commands

Use `./gradlew` to launch the dev profile with hot reload. Package for production with `./gradlew -Pprod clean bootJar`, or build a war via `./gradlew -Pprod -Pwar clean bootWar`. Run the standard verification pipeline with `./gradlew test integrationTest jacocoTestReport`, and trigger performance suites through `./gradlew gatlingRun`. Dockerized services can be started with `docker compose -f src/main/docker/services.yml up --wait`.

## Coding Style & Naming Conventions

Java sources target Java 17 and are checked by `./gradlew checkstyleNohttp`; keep imports ordered and use four-space indentation to satisfy the bundled Checkstyle rules. Prettier (with the Java plugin) formats markdown, JSON, YAML, and Java; run `npm run prettier:format` before large submissions. Favor package-by-feature naming (`...repository`, `...service`, `...web.rest`) to align with existing modules.

## Testing Guidelines

Write JUnit 5 unit tests alongside the code under test (suffix with `*Test`) and Spring integration tests in the corresponding package under `src/test/java`. Generate coverage with `./gradlew jacocoTestReport` and keep changes at or above the module’s current coverage level. Use Gatling simulations in `src/test/java/gatling/simulations` for performance-sensitive endpoints when throughput changes.

## Commit & Pull Request Guidelines

History currently uses concise, descriptive messages (see `Initial version of shoppingCartBackend...`); continue with short, imperative subjects and include relevant subsystem tags when useful (e.g., `rest: add cart item resource`). Break work into reviewable commits. Pull requests should summarize the change, link any tracker issue, note configuration impacts, and list the commands/tests executed; add screenshots or API samples when altering externally visible behavior.

## Environment & Services

The app expects Consul and database services; bootstrap dependencies with `npm run docker:consul:up` and `docker compose -f src/main/docker/postgresql.yml up --wait` before local runs. Default backend port is `8081` (see `package.json`), so avoid conflicts when running multiple services. Store secrets in environment variables or the Consul config store—never commit credentials to the repo.
