package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.textimport.ImportPlan
import javax.inject.Inject
import javax.inject.Singleton

/** Where the imported products go besides the catalogue. */
sealed interface ImportTarget {
    data object None : ImportTarget
    data class ExistingList(val listId: String) : ImportTarget
    data class NewList(val name: String) : ImportTarget
}

data class ImportResult(val created: Int, val matched: Int, val listId: String?)

/** Saves a reviewed [ImportPlan] in one transaction: new products, then (optionally) list items. */
@Singleton
class TextImportRepository @Inject constructor(
    private val db: AppDatabase,
    private val catalog: CatalogRepository,
    private val lists: ListRepository,
) {
    suspend fun import(plan: ImportPlan, target: ImportTarget): ImportResult = db.withTransaction {
        val tags = if (plan.tag.isBlank()) emptyList() else listOf(plan.tag)
        val items = ArrayList<Pair<String, Int>>()
        for (n in plan.newProducts) {
            items += catalog.saveProduct(Product(id = "", name = n.name, tags = tags)) to n.quantity
        }
        for (m in plan.matches) items += m.productId to m.quantity
        val listId = when (target) {
            ImportTarget.None -> null
            is ImportTarget.ExistingList -> target.listId
            is ImportTarget.NewList -> lists.create(target.name.ifBlank { "Imported list" })
        }
        if (listId != null) for ((productId, qty) in items) lists.addItem(listId, productId, qty)
        ImportResult(plan.newProducts.size, plan.matches.size, listId)
    }
}
