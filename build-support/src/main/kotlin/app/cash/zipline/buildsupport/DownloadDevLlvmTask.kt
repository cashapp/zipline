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

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.kotlin.gradle.targets.native.internal.KotlinNativeDownloadTask
import org.jetbrains.kotlin.konan.properties.KonanPropertiesLoader
import org.jetbrains.kotlin.konan.target.Distribution
import org.jetbrains.kotlin.konan.target.HostManager
import org.jetbrains.kotlin.konan.target.loadConfigurables

@DisableCachingByDefault
abstract class DownloadDevLlvmTask : DefaultTask() {
  // Text file in the build directory that points to the current konan dir
  @get:InputFile
  internal abstract val konanDirFile: RegularFileProperty

  @TaskAction
  fun download() {
    val host = HostManager.hostName
    val distribution = Distribution(
      konanDirFile.get().asFile.readText(),
      propertyOverrides = mapOf("llvmHome.$host" to "\$llvm.$host.dev"),
    )

    val loader = loadConfigurables(HostManager.host, distribution.properties, distribution.dependenciesDir) as KonanPropertiesLoader
    loader.downloadDependencies()
  }
}

fun Project.registerAndConfigureLlvmDevDownloadTask(): TaskProvider<DownloadDevLlvmTask> {
  val nativeTask = tasks.named("downloadKotlinNativeDistribution", KotlinNativeDownloadTask::class.java)
  val konanDirFile = nativeTask.flatMap { it.nativeDirectoryLocation }

  return tasks.register("downloadLlvmDev", DownloadDevLlvmTask::class.java) { task ->
    task.konanDirFile.set(konanDirFile)
    task.dependsOn(nativeTask)
  }
}
