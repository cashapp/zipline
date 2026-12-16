import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

buildscript {
  dependencies {
    classpath(libs.kotlin.gradle.plugin)
  }
  repositories {
    mavenCentral()
    gradlePluginPortal()
    google()
  }
}

plugins {
  `java-gradle-plugin`
}

apply(plugin = "org.jetbrains.kotlin.jvm")

dependencies {
  compileOnly(gradleApi())
  compileOnly(libs.kotlin.gradle.plugin)
  compileOnly(libs.kotlin.gradle.plugin.api)
}

repositories {
  mavenCentral()
}

gradlePlugin {
  plugins {
    create("ziplineBuild") {
      id = "app.cash.zipline.build"
      displayName = "Zipline Build plugin"
      description = "Gradle plugin for Zipline build things"
      implementationClass = "app.cash.zipline.buildsupport.ZiplineBuildPlugin"
    }
  }
}

val javaVersion = JavaVersion.VERSION_17
tasks.withType(JavaCompile::class).configureEach {
  sourceCompatibility = javaVersion.toString()
  targetCompatibility = javaVersion.toString()
}

tasks.withType(KotlinJvmCompile::class).configureEach {
  compilerOptions {
    jvmTarget.set(JvmTarget.fromTarget(javaVersion.toString()))
  }
}
