/*
 * Copyright (c) 2026 Pingolin LLC
 * This file is part of Pingolin Note.
 *
 * Pingolin Note is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Pingolin Note is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Pingolin Note. If not, see <https://www.gnu.org/licenses/>.
 */

package com.pingolin.note.storeage

import android.content.Context
import java.io.File

/**
 * What the phone keeps about store age checks, and
 * nothing else. Never what the store said: no age
 * group, install id, date of an answer or source.
 *
 *  - the "launched before" mark (T1) and the time of the last ask (T3, T4);
 *  - while the age screen holds the app: the account it holds, by id only;
 *  - while a parent hasn't approved the latest change: that change's id only;
 *  - whether auth kept this install's store id for an account (or the one ask
 *    for it was made), by account id only, never the store's id.
 */
interface StoreAgeMarks {
    fun launchedBefore(): Boolean
    fun markLaunched()
    fun lastAsk(): Long?
    fun recordAsk(at: Long)

    /** The account the age screen holds, or null. */
    fun youngerHold(): String?
    fun holdYounger(userId: String)
    fun releaseYounger()

    /** The change a parent hasn't approved, or null. */
    fun changeHold(): String?
    fun holdChange(changeId: String)
    fun releaseChange()

    /** This install's store id and auth, for an account: [InstallFlag], or null for none. */
    fun installFlag(): InstallFlag?
    fun setInstallFlag(flag: InstallFlag)
    fun clearInstallFlag()
}

/**
 * Auth and this install's store id, for [userId]: [kept] when auth said it
 * kept it; otherwise the one extra ask for it was made, and the id goes again
 * only with the regular checks (Utah allows other asks once in 12 months).
 */
class InstallFlag(val userId: String, val kept: Boolean) {
    internal fun line() = (if (kept) "kept " else "asked ") + userId

    companion object {
        internal fun parse(line: String?): InstallFlag? {
            val parts = line?.trim()?.split(' ')?.takeIf { it.size == 2 } ?: return null
            val kept = when (parts[0]) {
                "kept" -> true
                "asked" -> false
                else -> return null
            }
            return parts[1].takeIf { it.isNotEmpty() }?.let { InstallFlag(it, kept) }
        }
    }
}

/**
 * [StoreAgeMarks] as small files in `noBackupFilesDir`, so a restore onto
 * another phone brings none of them back (the app also has
 * `allowBackup="false"`), and a sign-out's wipe doesn't touch them: the engine
 * clears what goes with the account. One instance per process ([of]), read
 * once and then held, so the screens, the workers and the push receivers see
 * the same marks.
 */
class FileStoreAgeMarks(noBackupDir: File) : StoreAgeMarks {

    private val dir = File(noBackupDir, "store-age")
    private val launched = Mark(File(dir, "launched"))
    private val lastAskMark = Mark(File(dir, "last-ask"))
    private val younger = Mark(File(dir, "younger-hold"))
    private val change = Mark(File(dir, "change-hold"))
    private val install = Mark(File(dir, "install"))

    override fun launchedBefore(): Boolean = launched.read() != null
    override fun markLaunched() = launched.write("1")
    override fun lastAsk(): Long? = lastAskMark.read()?.toLongOrNull()
    override fun recordAsk(at: Long) = lastAskMark.write(at.toString())

    override fun youngerHold(): String? = younger.read()
    override fun holdYounger(userId: String) = younger.write(userId)
    override fun releaseYounger() = younger.delete()

    override fun changeHold(): String? = change.read()
    override fun holdChange(changeId: String) = change.write(changeId)
    override fun releaseChange() = change.delete()

    override fun installFlag(): InstallFlag? = InstallFlag.parse(install.read())
    override fun setInstallFlag(flag: InstallFlag) = install.write(flag.line())
    override fun clearInstallFlag() = install.delete()

    /** One small file, read once and then held; written through at once. */
    private inner class Mark(private val file: File) {
        private var known: String? = null
        private var read = false

        fun read(): String? = synchronized(this@FileStoreAgeMarks) {
            if (!read) {
                known = runCatching { file.takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null } }.getOrNull()
                read = true
            }
            known
        }

        fun write(value: String) = synchronized(this@FileStoreAgeMarks) {
            if (read && known == value) return@synchronized
            known = value
            read = true
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeText(value)
                if (!tmp.renameTo(file)) {
                    file.writeText(value)
                    tmp.delete()
                }
            }
            Unit
        }

        fun delete() = synchronized(this@FileStoreAgeMarks) {
            known = null
            read = true
            runCatching { file.delete() }
            Unit
        }
    }

    companion object {
        @Volatile private var instance: FileStoreAgeMarks? = null

        /** This process's marks. */
        fun of(context: Context): FileStoreAgeMarks =
            instance ?: synchronized(this) {
                instance ?: FileStoreAgeMarks(context.applicationContext.noBackupFilesDir).also { instance = it }
            }
    }
}

/**
 * For the parts of the app that run without a screen: while the age
 * screen holds the signed-in account, or a parent hasn't approved
 * the latest change, background work and push wakes do nothing: no
 * sync, no notification. Reads the marks only; never asks a store.
 */
object StoreAgeHolds {
    fun held(context: Context, userId: String?): Boolean = runCatching {
        val marks = FileStoreAgeMarks.of(context)
        marks.changeHold() != null || (!userId.isNullOrEmpty() && marks.youngerHold() == userId)
    }.getOrDefault(false)
}
