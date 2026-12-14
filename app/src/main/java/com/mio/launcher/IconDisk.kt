package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/*
 * Caché de iconos en disco, a prueba de archivos a medias.
 *
 * El fallo: un PNG guardado a medias (proceso cerrado, o dos hilos
 * escribiendo el mismo icono mientras otro lo lee, algo típico cuando las
 * apps se actualizan de madrugada) se decodificaba "con éxito" pero solo
 * traía las primeras filas: el icono salía cortado, con una franja arriba
 * y el resto transparente.
 *
 *  - Se escribe en un archivo temporal y se renombra (atómico).
 *  - Al leer se comprueba que el PNG termina en su marca IEND; si no, se
 *    borra y el icono se vuelve a dibujar solo.
 */
internal object IconDisk {
    private val IEND = byteArrayOf(
        0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
    )

    private fun complete(f: File): Boolean {
        val len = f.length()

        if (len < 70L) return false

        RandomAccessFile(f, "r").use {
            it.seek(len - IEND.size)

            val tail = ByteArray(IEND.size)

            it.readFully(tail)

            return tail.contentEquals(IEND)
        }
    }

    // null = no hay icono válido guardado (un archivo dañado se borra)
    fun read(file: File): Bitmap? {
        if (!file.exists()) return null

        return try {
            if (!complete(file)) {
                file.delete()

                null
            } else {
                BitmapFactory.decodeFile(file.path) ?: run {
                    file.delete()

                    null
                }
            }
        } catch (e: Throwable) {
            try {
                file.delete()
            } catch (e2: Throwable) {
            }

            null
        }
    }

    fun write(file: File, bmp: Bitmap) {
        val dir = file.parentFile ?: return

        dir.mkdirs()

        // Temporales abandonados (proceso cerrado a mitad de escritura)
        try {
            val old = System.currentTimeMillis() - 60_000L

            dir.listFiles()?.forEach {
                if (it.name.endsWith(".tmp") && it.lastModified() < old) it.delete()
            }
        } catch (e: Throwable) {
        }

        val tmp = File(dir, file.name + "." + Thread.currentThread().id + ".tmp")

        try {
            FileOutputStream(tmp).use {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                    throw java.io.IOException("compress")
                }

                it.flush()

                try {
                    it.fd.sync()
                } catch (e: Throwable) {
                }
            }

            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: Throwable) {
            tmp.delete()
        }
    }
}
