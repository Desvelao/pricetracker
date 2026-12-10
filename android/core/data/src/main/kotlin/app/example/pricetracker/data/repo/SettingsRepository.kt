package app.example.pricetracker.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.example.pricetracker.domain.DEFAULT_STALE_DAYS
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The stored mode, else the old "group by category" switch (on = CATEGORY), else NONE. Unknown values count as unset. */
internal fun resolveListGroupMode(stored: String?, legacyGroupByCategory: Boolean?): GroupMode =
    stored?.let { runCatching { GroupMode.valueOf(it) }.getOrNull() }
        ?: if (legacyGroupByCategory == true) GroupMode.CATEGORY else GroupMode.NONE

/**
 * Grouping of a screen's rows; each screen offers a subset. A product with several tags is listed under each of its
 * tags.
 */
enum class GroupMode { NONE, CATEGORY, TAG, STORE }

/** The screens, besides shopping lists ([Settings.listGroupMode]), that remember their grouping. */
enum class GroupKey { PRODUCTS, STORE_PRODUCTS, STALE_REVIEW, PURCHASE_LINES }

/** How shopping mode lays out an item: a name line and a price line, or all on one line. */
enum class ShoppingRowStyle { TWO_LINE, ONE_LINE }

/**
 * App settings, kept per phone in DataStore. In the sync flavour [currency], [staleDays] and [defaultAfterTrip] also
 * sync with the account (the `prefs` record, see the sync flavour's `Prefs`); everything else stays on the phone.
 */
data class Settings(
    val currency: String = "EUR",
    val staleDays: Int = DEFAULT_STALE_DAYS,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val lastBackupMillis: Long? = null,
    /** How list items are grouped (shopping lists and shopping mode). */
    val listGroupMode: GroupMode = GroupMode.NONE,
    /** Keep a downscaled copy of each scanned receipt photo. Off by default: receipts hold card digits and loyalty numbers. */
    val keepReceiptPhotos: Boolean = false,
    /** The shopping trip left open (list and store), so it can be resumed from anywhere. Device-local, not synced. */
    val activeShoppingListId: String? = null,
    val activeShoppingStoreId: String? = null,
    /** What finishing a trip does on lists without their own mode. Synced with the account in the sync flavour. */
    val defaultAfterTrip: AfterTrip = AfterTrip.SKIP,
    /** The sort chosen on each screen: [SortKey] name to the screen's own option name. Device-local, not synced. */
    val sorts: Map<SortKey, String> = emptyMap(),
    /** The grouping chosen on each [GroupKey] screen; absent means none. Device-local, not synced. */
    val groups: Map<GroupKey, GroupMode> = emptyMap(),
    /** Layout of shopping mode rows. Device-local, not synced. */
    val shoppingRowStyle: ShoppingRowStyle = ShoppingRowStyle.TWO_LINE,
) {
    fun groupOf(key: GroupKey): GroupMode = groups[key] ?: GroupMode.NONE
}

/** The screens that remember their sort. */
enum class SortKey { LISTS, LIST_ITEMS, PRODUCTS, PRODUCT_STORES, STORES, STORE_PRODUCTS, PURCHASES, PURCHASE_LINES }

/** The sort saved for [key], else [default] (also when the stored name is no longer an option). */
inline fun <reified T : Enum<T>> Settings.sortOf(key: SortKey, default: T): T =
    sorts[key]?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private object K {
        val currency = stringPreferencesKey("currency")
        val staleDays = intPreferencesKey("stale_days")
        val theme = stringPreferencesKey("theme")
        val lastBackup = longPreferencesKey("last_backup")
        /** Older versions stored only this switch; it is read when [listGroupMode] has never been set. */
        val legacyGroupByCategory = booleanPreferencesKey("group_by_category")
        val listGroupMode = stringPreferencesKey("list_group_mode")
        val keepReceiptPhotos = booleanPreferencesKey("keep_receipt_photos")
        val shoppingRowStyle = stringPreferencesKey("shopping_row_style")
        val activeShopList = stringPreferencesKey("active_shopping_list")
        val activeShopStore = stringPreferencesKey("active_shopping_store")
        val defaultAfterTrip = stringPreferencesKey("new_list_after_trip") // the key predates the rename
        fun sort(key: SortKey) = stringPreferencesKey("sort_" + key.name.lowercase(java.util.Locale.ROOT))
        fun group(key: GroupKey) = stringPreferencesKey("group_" + key.name.lowercase(java.util.Locale.ROOT))
    }

    val settings: Flow<Settings> = context.store.data.map { p ->
        Settings(
            currency = p[K.currency] ?: "EUR",
            staleDays = (p[K.staleDays] ?: DEFAULT_STALE_DAYS).coerceIn(1, 3650),
            themeMode = runCatching { ThemeMode.valueOf(p[K.theme] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
            lastBackupMillis = p[K.lastBackup],
            listGroupMode = resolveListGroupMode(p[K.listGroupMode], p[K.legacyGroupByCategory]),
            keepReceiptPhotos = p[K.keepReceiptPhotos] ?: false,
            activeShoppingListId = p[K.activeShopList], activeShoppingStoreId = p[K.activeShopStore],
            defaultAfterTrip = AfterTrip.of(p[K.defaultAfterTrip]),
            sorts = SortKey.entries.mapNotNull { k -> p[K.sort(k)]?.let { k to it } }.toMap(),
            groups = GroupKey.entries.mapNotNull { k -> GroupMode.entries.firstOrNull { it.name == p[K.group(k)] }?.let { k to it } }.toMap(),
            shoppingRowStyle = ShoppingRowStyle.entries.firstOrNull { it.name == p[K.shoppingRowStyle] } ?: ShoppingRowStyle.TWO_LINE,
        )
    }

    suspend fun setCurrency(code: String) { context.store.edit { it[K.currency] = code.uppercase() } }
    suspend fun setStaleDays(days: Int) { context.store.edit { it[K.staleDays] = days.coerceIn(1, 3650) } }
    suspend fun setTheme(mode: ThemeMode) { context.store.edit { it[K.theme] = mode.name } }
    suspend fun markBackup(millis: Long) { context.store.edit { it[K.lastBackup] = millis } }
    suspend fun setListGroupMode(mode: GroupMode) { context.store.edit { it[K.listGroupMode] = mode.name } }
    suspend fun setActiveShopping(listId: String, storeId: String) {
        context.store.edit { it[K.activeShopList] = listId; it[K.activeShopStore] = storeId }
    }
    suspend fun clearActiveShopping() { context.store.edit { it.remove(K.activeShopList); it.remove(K.activeShopStore) } }
    suspend fun setDefaultAfterTrip(mode: AfterTrip) { context.store.edit { it[K.defaultAfterTrip] = mode.name } }
    suspend fun setSort(key: SortKey, option: Enum<*>) { context.store.edit { it[K.sort(key)] = option.name } }
    suspend fun setGroup(key: GroupKey, mode: GroupMode) { context.store.edit { it[K.group(key)] = mode.name } }
    suspend fun setKeepReceiptPhotos(on: Boolean) { context.store.edit { it[K.keepReceiptPhotos] = on } }
    suspend fun setShoppingRowStyle(style: ShoppingRowStyle) { context.store.edit { it[K.shoppingRowStyle] = style.name } }
}
