package moe.fuqiuluo.shamrock.xposed.loader

import android.annotation.SuppressLint
import de.robv.android.xposed.XposedBridge
import moe.fuqiuluo.shamrock.helper.Level
import moe.fuqiuluo.shamrock.helper.LogCenter
import mqq.app.MobileQQ
import java.io.File
import java.util.zip.CRC32

internal object NativeLoader {
    private const val MAIN_LIB_NAME = "notehelper"
    private const val CACHE_LIB_NAME = "libqcache_ext.so"

    private val externalLibPath = MobileQQ.getContext()
        .getExternalFilesDir(null)!!.parentFile!!.resolve("Tencent/NoteHelper/lib")

    val isVoiceLoaded: Boolean
        get() {
            return externalLibPath.resolve("libffmpegkit.so").exists()
        }

    @Volatile
    private var mainLibLoaded = false

    /**
     * 使目标进程可以使用来自模块的库
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    fun load(name: String) {
        try {
            when (name) {
                MAIN_LIB_NAME -> loadMainLibrary()
                "clover" -> loadFromModuleDir(name)
                else -> loadExternalLibrary(name)
            }
        } catch (e: Throwable) {
            XposedBridge.log(e)
        }
    }

    /**
     * 把模块自带的主库复制到 QQ 自身私有目录后再加载，
     * 避免 /proc/<pid>/maps 中出现 /data/app/.../libnotehelper.so 跨包路径。
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadMainLibrary() {
        if (mainLibLoaded) return

        val context = MobileQQ.getContext()
        val source = runCatching {
            File(context.packageManager.getApplicationInfo("com.local.notehelper.hided", 0).nativeLibraryDir)
                .resolve("lib$MAIN_LIB_NAME.so")
        }.getOrElse {
            LogCenter.log("LoadLibrary(name = $MAIN_LIB_NAME) failed, cannot resolve module lib dir.", level = Level.ERROR)
            return
        }

        if (!source.exists()) {
            LogCenter.log("LoadLibrary(name = $MAIN_LIB_NAME) failed, file not exists.", level = Level.ERROR)
            return
        }

        try {
            val targetDir = context.filesDir
            if (!targetDir.exists()) targetDir.mkdirs()
            val target = targetDir.resolve(CACHE_LIB_NAME)
            syncLibrary(source, target)
            System.load(target.absolutePath)
            mainLibLoaded = true
            LogCenter.log("LoadLibrary(name = $MAIN_LIB_NAME)")
        } catch (e: Throwable) {
            // 复制/加载失败时回退到原始路径，保证功能可用（仅此降级路径会出现跨包 so 路径）。
            LogCenter.log("LoadLibrary(name = $MAIN_LIB_NAME) from private dir failed: ${e.message}", level = Level.WARN)
            loadFromModuleDir(MAIN_LIB_NAME)
        }
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadFromModuleDir(name: String) {
        val context = MobileQQ.getContext()
        val applicationInfo = context.packageManager.getApplicationInfo("com.local.notehelper.hided", 0)
        val file = File(applicationInfo.nativeLibraryDir)
        LogCenter.log("LoadLibrary(name = $name)")
        System.load(file.resolve("lib$name.so").also {
            if (!it.exists()) {
                LogCenter.log("LoadLibrary(name = $name) failed, file not exists.", level = Level.ERROR)
                return
            }
        }.absolutePath)
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadExternalLibrary(name: String) {
        val sourceFile = externalLibPath.resolve("lib$name.so")
        val soFile = MobileQQ.getContext().filesDir.parentFile!!.resolve("txlib").resolve("lib$name.so")
        if (!soFile.exists()) {
            if (!sourceFile.exists()) {
                LogCenter.log("LoadExternalLibrary(name = $name) failed, file not exists.", level = Level.ERROR)
                return
            } else {
                sourceFile.copyTo(soFile)
                Runtime.getRuntime().exec("chmod 755 ${soFile.absolutePath}").waitFor()
            }
        }
        LogCenter.log("LoadExternalLibrary(name = $name)")
        System.load(soFile.absolutePath)
    }

    /**
     * 源库与目标库大小 / CRC32 一致时跳过复制，否则原子替换。
     */
    private fun syncLibrary(source: File, target: File) {
        val needCopy = !target.exists()
            || target.length() != source.length()
            || !sameContent(source, target)
        if (needCopy) {
            val tmp = File(target.parentFile, "${CACHE_LIB_NAME}.tmp.${android.os.Process.myPid()}")
            if (tmp.exists()) tmp.delete()
            source.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            LogCenter.log("Updated cached native library: ${target.name}")
        }
        chmodReadableExecutable(target)
    }

    private fun sameContent(source: File, target: File): Boolean {
        return runCatching { crc32(source) == crc32(target) }.getOrDefault(false)
    }

    private fun crc32(file: File): Long {
        val crc = CRC32()
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    private fun chmodReadableExecutable(file: File) {
        runCatching {
            file.setReadable(true, false)
            file.setExecutable(true, false)
        }
        runCatching {
            Runtime.getRuntime().exec(arrayOf("chmod", "755", file.absolutePath)).waitFor()
        }
    }
}
