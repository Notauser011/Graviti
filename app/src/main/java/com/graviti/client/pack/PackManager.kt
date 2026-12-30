package com.graviti.client.pack

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.widget.Toast
import androidx.core.content.FileProvider
import com.graviti.client.data.GravitiPrefs
import com.graviti.client.data.ModuleRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Permanent Resource Pack Manager for Minecraft Bedrock (Android 8.0/8.1 External Storage).
 *
 * STRICT RULES:
 * - Static hardcoded v4 UUID constants ONLY (never randomly generated at runtime).
 * - Preserves all other user resource packs inside global_resource_packs.json.
 * - Creates global_resource_packs.json.bak before modifying.
 * - NEVER disables packs on app/service destroy.
 * - Provides 1-tap .mcpack FileProvider import fallback when com.mojang is unavailable.
 */
object PackManager {

    // STATIC HARDCODED v4 UUIDs — DO NOT CHANGE OR RANDOMIZE
    const val LOW_FIRE_PACK_NAME = "Graviti_LowFire"
    const val LOW_FIRE_HEADER_UUID = "7e4f8c2a-3b91-4d5e-a10f-6c8b2d4e9f01"
    const val LOW_FIRE_MODULE_UUID = "2a9d5e1c-8f34-4b7a-9c6d-1e0f3a5b7c02"

    const val FULLBRIGHT_PACK_NAME = "Graviti_Fullbright"
    const val FULLBRIGHT_HEADER_UUID = "9b1c4e7f-6a23-4f8d-b52e-8d0a4c6e2f03"
    const val FULLBRIGHT_MODULE_UUID = "4d6a8c0e-1f52-4a9b-8e3c-7b2d5f9a1e04"

    private const val PRIMARY_MOJANG_PATH =
        "/storage/emulated/0/Android/data/com.mojang.minecraftpe/files/games/com.mojang"
    private const val FALLBACK_MOJANG_PATH =
        "/storage/emulated/0/games/com.mojang"

    data class SyncResult(
        val foundMojangDir: Boolean,
        val pathUsed: String,
        val lowFireActive: Boolean,
        val fullbrightActive: Boolean,
        val message: String
    )

    fun resolveMojangDir(): File? {
        val primary = File(PRIMARY_MOJANG_PATH)
        if (primary.exists() && primary.isDirectory) return primary

        val fallback = File(FALLBACK_MOJANG_PATH)
        if (fallback.exists() && fallback.isDirectory) return fallback

        return null
    }

    /**
     * Syncs both persistent packs according to SharedPreferences.
     * Safe to call in MainActivity.onCreate(), right before launching Minecraft, and on toggle.
     */
    fun syncEnabledPacks(context: Context): SyncResult {
        val prefs = GravitiPrefs(context)
        val lowFireOn = prefs.isModuleEnabled(ModuleRegistry.ID_LOW_FIRE)
        val fullbrightOn = prefs.isModuleEnabled(ModuleRegistry.ID_FULLBRIGHT)

        if (!prefs.externalAutoSyncEnabled) {
            return SyncResult(
                foundMojangDir = resolveMojangDir() != null,
                pathUsed = "Auto-sync paused",
                lowFireActive = lowFireOn,
                fullbrightActive = fullbrightOn,
                message = "External auto-sync is OFF. Use 1-Tap Import .mcpack anytime."
            )
        }

        val mojangDir = resolveMojangDir()
            ?: return SyncResult(
                foundMojangDir = false,
                pathUsed = "Not found",
                lowFireActive = lowFireOn,
                fullbrightActive = fullbrightOn,
                message = "com.mojang not found. Use 1-Tap Import .mcpack (works in Application mode)."
            )

        return try {
            val resourcePacksDir = File(mojangDir, "resource_packs").apply { mkdirs() }
            val minecraftPeDir = File(mojangDir, "minecraftpe").apply { mkdirs() }
            val globalJsonFile = File(minecraftPeDir, "global_resource_packs.json")

            // 1. Always keep pack folders ready when enabled
            if (lowFireOn) {
                val target = File(resourcePacksDir, LOW_FIRE_PACK_NAME)
                writeLowFirePack(target)
                updateGlobalJson(globalJsonFile, LOW_FIRE_HEADER_UUID, add = true)
            } else {
                updateGlobalJson(globalJsonFile, LOW_FIRE_HEADER_UUID, add = false)
            }

            if (fullbrightOn) {
                val target = File(resourcePacksDir, FULLBRIGHT_PACK_NAME)
                writeFullbrightPack(target)
                updateGlobalJson(globalJsonFile, FULLBRIGHT_HEADER_UUID, add = true)
            } else {
                updateGlobalJson(globalJsonFile, FULLBRIGHT_HEADER_UUID, add = false)
            }

            // 2. Optional options.txt gamma tweak for Fullbright
            if (prefs.fullbrightGammaTweak) {
                updateOptionsGamma(File(minecraftPeDir, "options.txt"), fullbrightOn)
            }

            SyncResult(
                foundMojangDir = true,
                pathUsed = mojangDir.absolutePath,
                lowFireActive = lowFireOn,
                fullbrightActive = fullbrightOn,
                message = "Synced to ${mojangDir.name} (Low-Fire: ${if (lowFireOn) "ON" else "OFF"}, Fullbright: ${if (fullbrightOn) "ON" else "OFF"})"
            )
        } catch (e: Exception) {
            SyncResult(
                foundMojangDir = true,
                pathUsed = mojangDir.absolutePath,
                lowFireActive = lowFireOn,
                fullbrightActive = fullbrightOn,
                message = "Sync failed: ${e.message ?: "Permission denied"}"
            )
        }
    }

    /**
     * Generates a .mcpack ZIP in cache and opens it via FileProvider (ACTION_VIEW) for 1-tap import.
     */
    fun exportAndImportMcpack(context: Context, isLowFire: Boolean) {
        try {
            val packName = if (isLowFire) LOW_FIRE_PACK_NAME else FULLBRIGHT_PACK_NAME
            val cacheBase = File(context.cacheDir, "mcpacks").apply { mkdirs() }
            val stagingDir = File(cacheBase, "${packName}_staging").apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }

            if (isLowFire) {
                writeLowFirePack(stagingDir)
            } else {
                writeFullbrightPack(stagingDir)
            }

            val mcpackFile = File(cacheBase, "$packName.mcpack")
            zipDirectory(stagingDir, mcpackFile)
            stagingDir.deleteRecursively()

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                mcpackFile
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            // Target Minecraft PE directly when installed, with chooser fallback
            val mcIntent = Intent(intent).setPackage("com.mojang.minecraftpe")
            val launchedDirect = if (mcIntent.resolveActivity(context.packageManager) != null) {
                try {
                    context.grantUriPermission(
                        "com.mojang.minecraftpe",
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    context.startActivity(mcIntent)
                    true
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }

            if (!launchedDirect) {
                val chooser = Intent.createChooser(intent, "Import $packName into Minecraft").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
            }
        } catch (e: Exception) {
            Toast.makeText(
                context,
                "Could not export .mcpack: ${e.message ?: "unknown error"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun updateGlobalJson(jsonFile: File, headerUuid: String, add: Boolean) {
        val currentArray = if (jsonFile.exists()) {
            try {
                // Backup existing file before modifying
                val bakFile = File(jsonFile.parentFile, "global_resource_packs.json.bak")
                jsonFile.copyTo(bakFile, overwrite = true)
                val text = jsonFile.readText().trim()
                if (text.startsWith("[")) JSONArray(text) else JSONArray()
            } catch (_: Exception) {
                JSONArray()
            }
        } else {
            JSONArray()
        }

        val updated = JSONArray()
        if (add) {
            updated.put(
                JSONObject().apply {
                    put("pack_id", headerUuid)
                    put("version", JSONArray(listOf(1, 0, 0)))
                }
            )
        }

        // Copy all other entries without duplicating our pack_id
        for (i in 0 until currentArray.length()) {
            val obj = currentArray.optJSONObject(i) ?: continue
            val id = obj.optString("pack_id", "")
            if (id.equals(headerUuid, ignoreCase = true)) continue
            updated.put(obj)
        }

        jsonFile.parentFile?.mkdirs()
        jsonFile.writeText(updated.toString(2))
    }

    private fun updateOptionsGamma(optionsFile: File, enableBoost: Boolean) {
        if (!optionsFile.exists()) return
        try {
            val bakFile = File(optionsFile.parentFile, "options.txt.bak")
            if (!bakFile.exists()) {
                optionsFile.copyTo(bakFile, overwrite = true)
            }
            val lines = optionsFile.readLines().toMutableList()
            val targetValue = if (enableBoost) "10.0" else "0.5"
            var found = false
            for (i in lines.indices) {
                if (lines[i].startsWith("gfx_gamma:")) {
                    lines[i] = "gfx_gamma:$targetValue"
                    found = true
                    break
                }
            }
            if (!found && enableBoost) {
                lines.add("gfx_gamma:$targetValue")
            }
            optionsFile.writeText(lines.joinToString("\n"))
        } catch (_: Exception) {
            // Silently ignore if options.txt is locked or inaccessible
        }
    }

    private fun writeLowFirePack(root: File) {
        root.mkdirs()
        val manifest = createManifest(
            name = "Graviti Low-Fire",
            description = "Lowers first-person fire flames for cleaner PvP visibility.",
            headerUuid = LOW_FIRE_HEADER_UUID,
            moduleUuid = LOW_FIRE_MODULE_UUID
        )
        File(root, "manifest.json").writeText(manifest)
        writePackIcon(File(root, "pack_icon.png"), Color.parseColor("#F87171"), Color.parseColor("#FBBF24"))

        val blocksDir = File(root, "textures/blocks").apply { mkdirs() }
        writeLowFireTexture(File(blocksDir, "fire_0.png"), phaseShift = 0)
        writeLowFireTexture(File(blocksDir, "fire_1.png"), phaseShift = 1)
    }

    private fun writeFullbrightPack(root: File) {
        root.mkdirs()
        val manifest = createManifest(
            name = "Graviti Fullbright",
            description = "Simple-graphics-compatible high-brightness pack for dark caves.",
            headerUuid = FULLBRIGHT_HEADER_UUID,
            moduleUuid = FULLBRIGHT_MODULE_UUID
        )
        File(root, "manifest.json").writeText(manifest)
        writePackIcon(File(root, "pack_icon.png"), Color.parseColor("#FBBF24"), Color.parseColor("#22D3EE"))

        // Simple-graphics-compatible fog + global lighting boost
        val fogsDir = File(root, "fogs").apply { mkdirs() }
        val fogJson = JSONObject().apply {
            put("format_version", "1.16.100")
            put("minecraft:fog_settings", JSONObject().apply {
                put("description", JSONObject().put("identifier", "graviti:fullbright_fog"))
                put("distance", JSONObject().apply {
                    put("air", JSONObject().apply {
                        put("fog_start", 0.99)
                        put("fog_end", 1.0)
                        put("fog_color", "#FFFFFF")
                        put("render_distance_type", "render")
                    })
                })
            })
        }
        File(fogsDir, "default_fog.json").writeText(fogJson.toString(2))

        val lightingDir = File(root, "lighting").apply { mkdirs() }
        val lightingJson = JSONObject().apply {
            put("format_version", "1.21.0")
            put("minecraft:lighting_settings", JSONObject().apply {
                put("description", JSONObject().put("identifier", "graviti:fullbright_lighting"))
                put("directional_lights", JSONObject().apply {
                    put("orbital", JSONObject().apply {
                        put("sun", JSONObject().apply {
                            put("illuminance", 15.0)
                            put("color", JSONArray(listOf(1.0, 1.0, 1.0)))
                        })
                        put("moon", JSONObject().apply {
                            put("illuminance", 12.0)
                            put("color", JSONArray(listOf(0.95, 0.97, 1.0)))
                        })
                    })
                })
            })
        }
        File(lightingDir, "global.json").writeText(lightingJson.toString(2))

        // Bright 16x16 ambient lightmap texture
        val envDir = File(root, "textures/environment").apply { mkdirs() }
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        FileOutputStream(File(envDir, "brightness_lightmap.png")).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
    }

    private fun createManifest(
        name: String,
        description: String,
        headerUuid: String,
        moduleUuid: String
    ): String {
        val version = JSONArray(listOf(1, 0, 0))
        val minEngine = JSONArray(listOf(1, 16, 0))
        val obj = JSONObject().apply {
            put("format_version", 2)
            put("header", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("uuid", headerUuid)
                put("version", version)
                put("min_engine_version", minEngine)
            })
            put("modules", JSONArray().put(
                JSONObject().apply {
                    put("type", "resources")
                    put("uuid", moduleUuid)
                    put("version", version)
                }
            ))
        }
        return obj.toString(2)
    }

    /**
     * Generates a 16x16 lowered flame texture (transparent upper 65%, subtle glowing flame bottom).
     */
    private fun writeLowFireTexture(outFile: File, phaseShift: Int) {
        val size = 16
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (x in 0 until size) {
            val wave = ((x + phaseShift * 3) % 4)
            val height = 3 + (if (wave == 1 || wave == 2) 2 else 0)
            val top = size - height
            for (y in top until size) {
                val frac = (y - top).toFloat() / height.toFloat()
                paint.color = when {
                    frac < 0.35f -> Color.argb(175, 255, 196, 61)
                    frac < 0.7f -> Color.argb(215, 255, 118, 36)
                    else -> Color.argb(235, 232, 69, 44)
                }
                canvas.drawPoint(x.toFloat(), y.toFloat(), paint)
            }
        }

        FileOutputStream(outFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
    }

    private fun writePackIcon(outFile: File, colorStart: Int, colorEnd: Int) {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                Color.parseColor("#0D1128"), Color.parseColor("#04050B"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            shader = LinearGradient(
                8f, 8f, size - 8f, size - 8f,
                colorStart, colorEnd, Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(size / 2f, size / 2f, 20f, ringPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorEnd }
        canvas.drawCircle(size / 2f + 16f, size / 2f - 14f, 4f, dotPaint)

        FileOutputStream(outFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
    }

    private fun zipDirectory(sourceDir: File, outZip: File) {
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            val baseLen = sourceDir.absolutePath.length + 1
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val entryName = file.absolutePath.substring(baseLen).replace(File.separatorChar, '/')
                zos.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { input -> input.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }
}
