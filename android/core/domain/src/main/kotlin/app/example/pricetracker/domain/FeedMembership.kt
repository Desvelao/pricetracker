package app.example.pricetracker.domain

/** One of this account's price feeds, as the phone knows it. */
data class OwnFeed(val id: String, val name: String, val published: Boolean)

/** One feed rule: `all`, or a `store` or `product` target (the server copies the matching prices). */
data class FeedRuleRef(val feedId: String, val kind: String, val targetId: String?)

/** This account's feeds and their rules. Empty when nothing is shared (and always offline). */
data class FeedSetup(val feeds: List<OwnFeed> = emptyList(), val rules: List<FeedRuleRef> = emptyList()) {
    companion object { val EMPTY = FeedSetup() }
}

/**
 * Which of the user's products are in which feed, worked out on the phone from the rules the same way the server does:
 * a product is in a feed when the feed has a rule for it, an `all` rule, or a `store` rule for a store that prices it.
 * Only products with a price are copied by the server, so `all` and `store` rules need one; a `product` rule is shown
 * at once (the product enters the feed with its first price). [byProduct], used for marks and the filter, counts only
 * published feeds (an unpublished feed shares nothing); [productsOf] is the feed's own list and keeps the rules' products.
 */
object FeedMembership {
    /** Product id -> the published feeds it is in, by feed name. [storesByProduct] has the stores of each product's prices. */
    fun byProduct(setup: FeedSetup, storesByProduct: Map<String, Set<String>>): Map<String, List<OwnFeed>> {
        if (setup.feeds.none { it.published }) return emptyMap()
        val out = HashMap<String, MutableList<OwnFeed>>()
        for (feed in setup.feeds.filter { it.published }) for (id in productsOf(feed.id, setup, storesByProduct)) out.getOrPut(id) { mutableListOf() } += feed
        return out.mapValues { (_, feeds) -> feeds.sortedBy { it.name.lowercase() } }
    }

    fun productsOf(feedId: String, setup: FeedSetup, storesByProduct: Map<String, Set<String>>): Set<String> {
        val rules = setup.rules.filter { it.feedId == feedId }
        if (rules.isEmpty()) return emptySet()
        val all = rules.any { it.kind == "all" }
        val stores = rules.filter { it.kind == "store" }.mapNotNull { it.targetId }.toSet()
        val explicit = rules.filter { it.kind == "product" }.mapNotNull { it.targetId }.toSet()
        val priced = storesByProduct.filter { (_, s) -> s.isNotEmpty() }
        return explicit + priced.filter { (_, s) -> all || s.any { it in stores } }.keys
    }

    /** True when [productId] is in the feed only because of an `all` or `store` rule: a product rule cannot remove it. */
    fun isIndirect(feedId: String, productId: String, setup: FeedSetup): Boolean =
        setup.rules.none { it.feedId == feedId && it.kind == "product" && it.targetId == productId } &&
            setup.rules.any { it.feedId == feedId && (it.kind == "all" || it.kind == "store") }
}
