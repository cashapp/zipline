/*
 * Copyright (C) 2026 Cash App
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.cash.zipline.buildsupport

import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

class ZiplineBuildPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    val extImpl = ZiplineBuildExtensionImpl(target)
    // Default Java version targeting
    extImpl.targets(ZiplineBuildTarget.Runtime)

    target.extensions.add(
      ZiplineBuildExtension::class.java,
      "ziplineBuild",
      ZiplineBuildExtensionImpl(target),
    )
  }
}

private class ZiplineBuildExtensionImpl(private val project: Project) : ZiplineBuildExtension {
  override fun targets(target: ZiplineBuildTarget) {
    val javaVersion = when (target) {
      ZiplineBuildTarget.Runtime -> JavaVersion.VERSION_11
      ZiplineBuildTarget.BuildTools -> JavaVersion.VERSION_17
    }
    project.tasks.withType(KotlinJvmCompile::class.java).configureEach {
      it.compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(javaVersion.toString()))
      }
    }

    project.tasks.withType(JavaCompile::class.java).configureEach {
      it.sourceCompatibility = javaVersion.toString()
      it.targetCompatibility = javaVersion.toString()
    }
  }
}
