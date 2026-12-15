rootProject.name = "zipline-root"

include(":zipline")
include(":zipline-android-ndk")
include(":zipline-api-validator")
include(":zipline-bytecode")
include(":zipline-cli")
include(":zipline-cryptography")
include(":zipline-gradle-plugin")
include(":zipline-kotlin-plugin")
include(":zipline-kotlin-plugin-tests")
include(":zipline-loader")
include(":zipline-loader-testing")
include(":zipline-profiler")
include(":zipline-testing")

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

includeBuild("build-support") {
  dependencySubstitution {
    substitute(module("app.cash.zipline.build:gradle-plugin")).using(project(":"))
  }
}
