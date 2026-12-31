# Third-party notices

netrecorder is licensed under GNU GPLv3. Its APK and source build depend on the
open-source components below. Names and marks remain the property of their
respective owners. Each component is used under its own license; these notices
do not replace the license terms supplied by the component's project.

## Runtime and Android libraries

The following direct runtime dependencies are AndroidX/Jetpack libraries from
Google, distributed under the Apache License 2.0:

| Component | Version | Purpose |
| --- | --- | --- |
| AndroidX Core KTX | 1.20.0 | Android platform helpers |
| AndroidX Activity Compose | 1.13.1 | Compose activity integration |
| Jetpack Compose UI | 1.13.1 | Declarative application UI |
| Jetpack Compose Graphics | 1.13.1 | Compose drawing and graphics |
| Jetpack Compose UI Tooling Preview | 1.13.1 | Compose preview annotations |
| Jetpack Compose Material 3 | 1.5.0 | Material 3 interface components |
| AndroidX Window | 1.5.0 | Adaptive window layout |
| AndroidX Glance AppWidget | 1.3.0-alpha02 | 2×2, 4×2 and 4×4 widgets |
| AndroidX WorkManager Runtime KTX | 2.12.0 | Local scheduled collection |
| AndroidX Room3 Runtime | 3.0.3 | On-device ledger database |

The Kotlin standard library and coroutine runtime used by these components are
from JetBrains and contributors and are distributed under the Apache License
2.0. The release also contains Apache-2.0-licensed transitive dependencies of
the AndroidX libraries above, including AndroidX annotations, collection,
concurrent futures, lifecycle, savedstate, startup, SQLite, DataStore and
Protobuf runtime components where selected by their dependency metadata.
`kotlinx-coroutines-android` 1.11.0 is licensed under Apache-2.0.

Apache License 2.0: <https://www.apache.org/licenses/LICENSE-2.0>

## Build and test tools

These components help build or test the project and are not all embedded as
runtime features:

| Component | Version | License |
| --- | --- | --- |
| Gradle Wrapper / Gradle | 9.9.4 | Apache License 2.0 |
| Android Gradle Plugin | 9.5.3 | Apache License 2.0 |
| Kotlin Gradle plugins | 2.5.0 | Apache License 2.0 |
| KSP | 2.3.7 | Apache License 2.0 |
| AndroidX Room Gradle plugin | 3.0.3 | Apache License 2.0 |
| JUnit 4 | 4.13.2 | Eclipse Public License 1.0 |
| Robolectric | 4.18.1 | Apache License 2.0 |
| AndroidX Test Core | 1.7.0 | Apache License 2.0 |
| Jetpack Compose UI Test | 1.13.1 | Apache License 2.0 |
| kotlinx-coroutines-test | 1.11.0 | Apache License 2.0 |

Eclipse Public License 1.0: <https://www.eclipse.org/legal/epl-v10.html>

## Upstream work

Traffic Light <https://github.com/leekleak/traffic-light> is the upstream
project for this work and is distributed under GNU GPLv3. Copyright remains
with its respective authors and contributors. See NOTICE and LICENSE for the
upstream attribution and modification statement.

This inventory covers direct dependencies declared by the public snapshot and
the principal runtime transitives they select. Gradle metadata for the exact
build remains available from `./gradlew :app-ledger:dependencies`; third-party
license and copyright notices included in resolved artifacts retain effect.
