
package com.mio.launcher.layout

import android.content.Context
import android.content.SharedPreferences
import com.mio.launcher.TODAY_ROWS
import com.mio.launcher.models.AppFolder
import com.mio.launcher.models.AppItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class LayoutStore(
    context: Context,
    private val cols: Int = 4,
    private val rows: Int = 6
) {
    private val perPage = cols * rows

    // La página de Widgets (pages[0]) es más alta: se desplaza hacia abajo
    private val todayPerPage = cols * TODAY_ROWS

    private val prefs: SharedPreferences =
        context.getSharedPreferences("layout", Context.MODE_PRIVATE)

    val pages = mutableListOf<Array<String?>>()
    val dock = arrayOfNulls<String>(4)

    // Páginas ocultas de la pantalla de inicio (Editar páginas). No están en
    // `pages`, así que el resto del Launcher no las ve; `index` es su posición
    // entre las páginas de apps (0 = la primera, sin contar la de Widgets)
    class HiddenPage(var index: Int, val cells: Array<String?>)

    val hiddenPages = mutableListOf<HiddenPage>()

    val folders = LinkedHashMap<String, AppFolder>()

    // Nombres personalizados (Editar inicio): paquete -> nombre de la app
    // y id de widget -> nombre del widget. Sin entrada = nombre original
    val customNames = HashMap<String, String>()
    val widgetNames = HashMap<Int, String>()

    var firstRun = false
        private set

    companion object {
        private const val FOLDER_PREFIX = "@folder:"
        private const val WIDGET_PREFIX = "@widget:"
    }

    // Casillas reservadas por un widget: cada casilla que ocupa guarda
    // "@widget:<id>" (el widget en sí lo dibuja HomeViewWidgets.kt)
    fun isWidgetSlot(value: String?): Boolean =
        value?.startsWith(WIDGET_PREFIX) == true

    fun widgetSlot(id: Int): String = WIDGET_PREFIX + id

    fun widgetIdFromSlot(value: String?): Int? {
        if (!isWidgetSlot(value)) return null
        return value!!.removePrefix(WIDGET_PREFIX).toIntOrNull()
    }

    fun isFolderSlot(value: String?): Boolean =
        value?.startsWith(FOLDER_PREFIX) == true

    fun folderIdFromSlot(value: String?): String? {
        if (!isFolderSlot(value)) return null
        return value!!.removePrefix(FOLDER_PREFIX)
    }

    fun folderSlot(id: String): String = FOLDER_PREFIX + id

    fun getFolderFromSlot(value: String?): AppFolder? {
        val id = folderIdFromSlot(value) ?: return null
        return folders[id]
    }

    fun load() {
        pages.clear()
        folders.clear()

        val saved = prefs.getString("pages", null)

        if (saved != null) {
            val hasToday = prefs.getBoolean("todayPage", false)

            for (pageStr in saved.split(";")) {
                // pages[0] es la de Widgets cuando ya está guardada así
                val size = if (hasToday && pages.isEmpty()) todayPerPage else perPage

                val arr = arrayOfNulls<String>(size)
                val parts = pageStr.split(",")

                for (i in 0 until size) {
                    val s = parts.getOrNull(i)
                    arr[i] = if (s.isNullOrEmpty()) null else s
                }

                pages.add(arr)
            }
        }

        if (pages.isEmpty()) {
            pages.add(arrayOfNulls(perPage))
        }

        // Página de Widgets: siempre es la primera (pages[0]), a la izquierda
        // del inicio. No lleva apps ni cuenta en los puntos de página
        if (!prefs.getBoolean("todayPage", false)) {
            pages.add(0, arrayOfNulls(todayPerPage))
        }

        hiddenPages.clear()

        val savedHidden = prefs.getString("hiddenPages", null)

        if (!savedHidden.isNullOrEmpty()) {
            for (entry in savedHidden.split(";")) {
                val bar = entry.indexOf('|')

                if (bar < 0) continue

                val idx = entry.substring(0, bar).toIntOrNull() ?: continue
                val parts = entry.substring(bar + 1).split(",")

                val arr = arrayOfNulls<String>(perPage)

                for (i in 0 until perPage) {
                    val v = parts.getOrNull(i)
                    arr[i] = if (v.isNullOrEmpty()) null else v
                }

                hiddenPages.add(HiddenPage(idx, arr))
            }
        }

        dock.fill(null)

        val savedDock = prefs.getString("dock", null)

        if (savedDock != null) {
            val parts = savedDock.split(",")

            for (i in 0 until 4) {
                val s = parts.getOrNull(i)
                dock[i] = if (s.isNullOrEmpty()) null else s
            }
        }

        loadFolders()
        loadNames()

        firstRun = saved == null
    }

    private fun loadNames() {
        customNames.clear()
        widgetNames.clear()

        try {
            val apps = JSONObject(prefs.getString("customNames", null) ?: "{}")

            for (key in apps.keys()) {
                val v = apps.optString(key, "")

                if (v.isNotBlank()) customNames[key] = v
            }

            val wids = JSONObject(prefs.getString("widgetNames", null) ?: "{}")

            for (key in wids.keys()) {
                val id = key.toIntOrNull() ?: continue
                val v = wids.optString(key, "")

                if (v.isNotBlank()) widgetNames[id] = v
            }
        } catch (_: Exception) {
            // Datos dañados: se vuelve a los nombres originales
        }
    }

    // null o vacío = volver al nombre original
    fun setAppName(pkg: String, name: String?) {
        val clean = name?.trim().orEmpty()

        if (clean.isEmpty()) customNames.remove(pkg) else customNames[pkg] = clean

        save()
    }

    fun setWidgetName(id: Int, name: String?) {
        val clean = name?.trim().orEmpty()

        if (clean.isEmpty()) widgetNames.remove(id) else widgetNames[id] = clean

        save()
    }

    private fun loadFolders() {
        val raw = prefs.getString("folders", null) ?: return

        try {
            val array = JSONArray(raw)

            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue

                val id = item.optString("id")
                if (id.isBlank()) continue

                val name = item.optString("name", "Carpeta")
                val appArray = item.optJSONArray("apps") ?: JSONArray()
                val appList = mutableListOf<String>()

                for (j in 0 until appArray.length()) {
                    val pkg = appArray.optString(j)
                    if (pkg.isNotBlank() && !appList.contains(pkg)) {
                        appList.add(pkg)
                    }
                }

                if (appList.size >= 2) {
                    folders[id] = AppFolder(id, name, appList)
                }
            }
        } catch (_: Exception) {
            folders.clear()
        }
    }

    fun save() {
        val pageData = pages.joinToString(";") { page ->
            page.joinToString(",") { it ?: "" }
        }

        val dockData = dock.joinToString(",") { it ?: "" }

        val folderArray = JSONArray()

        for (folder in folders.values) {
            val item = JSONObject()
            val appArray = JSONArray()

            folder.apps.forEach { appArray.put(it) }

            item.put("id", folder.id)
            item.put("name", folder.name)
            item.put("apps", appArray)

            folderArray.put(item)
        }

        val hiddenData = hiddenPages.joinToString(";") { h ->
            h.index.toString() + "|" +
                h.cells.joinToString(",") { it ?: "" }
        }

        val namesObj = JSONObject()
        for ((k, v) in customNames) namesObj.put(k, v)

        val widgetNamesObj = JSONObject()
        for ((k, v) in widgetNames) widgetNamesObj.put(k.toString(), v)

        prefs.edit()
            .putString("customNames", namesObj.toString())
            .putString("widgetNames", widgetNamesObj.toString())
            .putString("pages", pageData)
            .putString("hiddenPages", hiddenData)
            .putString("dock", dockData)
            .putString("folders", folderArray.toString())
            .putBoolean("todayPage", true)
            .commit()
    }

    /**
     * Elimina aplicaciones desinstaladas,
     * conserva las carpetas válidas y coloca las nuevas.
     */
    fun reconcile(
        apps: Map<String, AppItem>,
        // Apps que siguen instaladas aunque el sistema no las devuelva ahora
        // (justo tras un reinicio o durante una actualización): se conservan
        // donde estaban en vez de borrarlas del inicio y de sus carpetas
        stillInstalled: (String) -> Boolean = { false }
    ) {
        val folderPackages = HashSet<String>()

        // Limpiar el contenido de las carpetas.
        val folderIterator = folders.iterator()

        while (folderIterator.hasNext()) {
            val folder = folderIterator.next().value

            folder.apps.removeAll { pkg ->
                (!apps.containsKey(pkg) && !stillInstalled(pkg)) ||
                    !folderPackages.add(pkg)
            }

            if (folder.apps.size < 2) {
                folderIterator.remove()
            }
        }

        // Eliminar referencias a carpetas inexistentes.
        val referencedFolders = HashSet<String>()

        fun cleanFolderSlots(array: Array<String?>) {
            for (i in array.indices) {
                val value = array[i] ?: continue

                if (isFolderSlot(value)) {
                    val id = folderIdFromSlot(value)

                    if (id == null || !folders.containsKey(id)) {
                        array[i] = null
                    } else {
                        referencedFolders.add(id)
                    }
                }
            }
        }

        pages.forEach { cleanFolderSlots(it) }
        hiddenPages.forEach { cleanFolderSlots(it.cells) }
        cleanFolderSlots(dock)

        // Eliminar carpetas que ya no tienen una posición.
        folders.keys.retainAll(referencedFolders)

        val placed = HashSet<String>()

        // Las aplicaciones dentro de carpetas ya están colocadas.
        for (id in referencedFolders) {
            folders[id]?.apps?.forEach { placed.add(it) }
        }

        // Limpiar aplicaciones normales de las páginas.
        fun cleanApps(array: Array<String?>) {
            for (i in array.indices) {
                val value = array[i] ?: continue

                if (isFolderSlot(value) || isWidgetSlot(value)) continue

                if (!apps.containsKey(value) && !stillInstalled(value)) {
                    array[i] = null
                } else {
                    // Una app puede estar varias veces en el inicio
                    // (copias arrastradas desde la biblioteca)
                    placed.add(value)
                }
            }
        }

        pages.forEach { cleanApps(it) }
        hiddenPages.forEach { cleanApps(it.cells) }
        cleanApps(dock)

        if (firstRun) {
            val wanted = listOf(
                listOf("phone", "teléfono", "telefono"),
                listOf("messages", "mensajes", "messaging"),
                listOf("browser", "internet", "navegador", "chrome"),
                listOf("camera", "cámara", "camara")
            )

            var dockIndex = 0

            for (names in wanted) {
                val match = apps.values.firstOrNull {
                    it.label.lowercase() in names &&
                        !placed.contains(it.pkg)
                }

                if (match != null && dockIndex < 4) {
                    dock[dockIndex] = match.pkg
                    placed.add(match.pkg)
                    dockIndex++
                }
            }

            for (i in 0 until 4) {
                if (dock[i] == null) {
                    val next = apps.values.firstOrNull {
                        !placed.contains(it.pkg)
                    } ?: break

                    dock[i] = next.pkg
                    placed.add(next.pkg)
                }
            }

            firstRun = false
        }

        // Colocar aplicaciones nuevas.
        for (app in apps.values) {
            if (placed.contains(app.pkg)) continue

            var done = false

            // La página 0 es la de Widgets: las apps van desde la 1
            for (pi in 1 until pages.size) {
                val page = pages[pi]
                val index = page.indexOfFirst { it == null }

                if (index >= 0) {
                    page[index] = app.pkg
                    done = true
                    break
                }
            }

            if (!done) {
                val newPage = arrayOfNulls<String>(perPage)
                newPage[0] = app.pkg
                pages.add(newPage)
            }

            placed.add(app.pkg)
        }

        trimEmptyPages()
    }

    /**
     * Crea una carpeta a partir de dos aplicaciones.
     * La carpeta ocupa la posición de la primera aplicación.
     */
    fun createFolder(
        firstPkg: String,
        secondPkg: String,
        name: String = "Carpeta"
    ): AppFolder? {
        if (firstPkg == secondPkg) return null

        val location = findPackage(firstPkg)
            ?: findPackage(secondPkg)

        removePackage(firstPkg)
        removePackage(secondPkg)

        val id = UUID.randomUUID().toString()

        val folder = AppFolder(
            id = id,
            name = name,
            apps = mutableListOf(firstPkg, secondPkg)
        )

        folders[id] = folder

        val slot = folderSlot(id)

        if (location != null) {
            if (location.first) {
                dock[location.third] = slot
            } else {
                pages.getOrNull(location.second)?.set(location.third, slot)
            }
        } else {
            placeInFirstEmptySlot(slot)
        }

        save()
        return folder
    }

    /**
     * Añade una aplicación a una carpeta existente.
     */
    fun addAppToFolder(folderId: String, pkg: String): Boolean {
        val folder = folders[folderId] ?: return false

        if (folder.apps.contains(pkg)) return false

        removePackage(pkg)

        folders.values.forEach { other ->
            if (other.id != folderId) {
                other.apps.remove(pkg)
            }
        }

        folder.apps.add(pkg)
        save()

        return true
    }

    /**
     * Quita una aplicación de una carpeta.
     * Si queda una sola aplicación, la carpeta desaparece
     * y la aplicación restante ocupa su posición.
     */
    fun removeAppFromFolder(folderId: String, pkg: String): Boolean {
        val folder = folders[folderId] ?: return false

        if (!folder.apps.remove(pkg)) return false

        if (folder.apps.size < 2) {
            val remaining = folder.apps.firstOrNull()
            val slot = folderSlot(folderId)

            replaceSlot(slot, remaining)

            folders.remove(folderId)
        }

        save()
        return true
    }

    fun renameFolder(folderId: String, newName: String): Boolean {
        val folder = folders[folderId] ?: return false

        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return false

        folder.name = cleanName
        save()

        return true
    }

    private fun findPackage(pkg: String): Triple<Boolean, Int, Int>? {
        for (pageIndex in pages.indices) {
            val index = pages[pageIndex].indexOf(pkg)

            if (index >= 0) {
                return Triple(false, pageIndex, index)
            }
        }

        val dockIndex = dock.indexOf(pkg)

        if (dockIndex >= 0) {
            return Triple(true, -1, dockIndex)
        }

        return null
    }

    private fun removePackage(pkg: String) {
        pages.forEach { page ->
            for (i in page.indices) {
                if (page[i] == pkg) page[i] = null
            }
        }

        for (i in dock.indices) {
            if (dock[i] == pkg) dock[i] = null
        }

        folders.values.forEach { folder ->
            folder.apps.remove(pkg)
        }
    }

    private fun replaceSlot(oldValue: String, newValue: String?) {
        for (page in pages) {
            for (i in page.indices) {
                if (page[i] == oldValue) {
                    page[i] = newValue
                    return
                }
            }
        }

        for (i in dock.indices) {
            if (dock[i] == oldValue) {
                dock[i] = newValue
                return
            }
        }
    }

    private fun placeInFirstEmptySlot(value: String) {
        for (pi in 1 until pages.size) {
            val page = pages[pi]
            val index = page.indexOfFirst { it == null }

            if (index >= 0) {
                page[index] = value
                return
            }
        }

        val newPage = arrayOfNulls<String>(perPage)
        newPage[0] = value
        pages.add(newPage)
    }

    /**
     * Todas las páginas de apps en su orden original (sin la de Widgets),
     * cada una con `true` si está oculta.
     */
    fun fullIconPages(): MutableList<Pair<Array<String?>, Boolean>> {
        val full = ArrayList<Pair<Array<String?>, Boolean>>()

        for (i in 1 until pages.size) {
            full.add(Pair(pages[i], false))
        }

        for (h in hiddenPages.sortedBy { it.index }) {
            full.add(
                h.index.coerceIn(0, full.size),
                Pair(h.cells, true)
            )
        }

        return full
    }

    /**
     * Oculta o muestra la página `fullIndex` (posición en fullIconPages()).
     * Devuelve false si no se puede: siempre queda una página visible.
     */
    fun setPageHidden(fullIndex: Int, hidden: Boolean): Boolean {
        val full = fullIconPages()

        if (fullIndex < 0 || fullIndex >= full.size) return false

        if (full[fullIndex].second == hidden) return true

        if (hidden && full.count { !it.second } <= 1) return false

        full[fullIndex] = Pair(full[fullIndex].first, hidden)

        rebuildPages(full)

        return true
    }

    /**
     * Mueve la página `from` a la posición `to` (posiciones de
     * fullIconPages()). Las páginas ocultas conservan su estado.
     */
    fun movePage(from: Int, to: Int): Boolean {
        val full = fullIconPages()

        if (from < 0 || from >= full.size) return false
        if (to < 0 || to >= full.size) return false
        if (from == to) return true

        val item = full.removeAt(from)
        full.add(to, item)

        rebuildPages(full)

        return true
    }

    private fun rebuildPages(full: List<Pair<Array<String?>, Boolean>>) {
        val today = pages[0]

        pages.clear()
        pages.add(today)
        hiddenPages.clear()

        for (i in full.indices) {
            if (full[i].second) {
                hiddenPages.add(HiddenPage(i, full[i].first))
            } else {
                pages.add(full[i].first)
            }
        }
    }

    // ¿Está este widget en una página oculta? (no hay que borrarlo)
    fun hiddenHasWidget(id: Int): Boolean {
        val slot = widgetSlot(id)

        return hiddenPages.any { h -> h.cells.any { it == slot } }
    }

    fun trimEmptyPages(currentPage: Int = 1): Int {
        // pages[0] (Widgets) y la primera página de apps nunca se eliminan
        while (
            pages.size > 2 &&
            pages[pages.size - 1].all { it == null }
        ) {
            pages.removeAt(pages.size - 1)
        }

        return if (currentPage > pages.size - 1) {
            pages.size - 1
        } else {
            currentPage
        }
    }

    fun askedNotif(): Boolean =
        prefs.getBoolean("askedNotif", false)

    fun setAskedNotif() {
        prefs.edit().putBoolean("askedNotif", true).apply()
    }
}
