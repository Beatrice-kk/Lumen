package com.subhashh.lumen.data

internal data class AdministrativePhotos(val name: ChinaPlaces.Name, val photos: List<LocatedMedia>)

/** Only aliases of administrative levels present in the offline lookup are searched. */
internal fun ChinaPlaces.Name.matchesPlaceQuery(query: String): Boolean {
    val parts = listOf(province, city, county).filter { it.isNotEmpty() }.distinct()
    if (parts.isEmpty()) return false
    val terms = query.trim().split(Regex("""[\s·,，/]+""")).filter(String::isNotEmpty)
    if (terms.isEmpty()) return false
    if (terms.size > 1) {
        return terms.all { term -> parts.any { it.placeNames().contains(term) } }
    }
    val term = terms.single()
    if (parts.any { it.placeNames().contains(term) }) return true
    // Permit a contiguous hierarchy, e.g. 杭州市西湖区 or 杭州西湖区.
    for (start in parts.indices) {
        var prefixes = setOf("")
        for (part in parts.drop(start)) {
            prefixes = prefixes.flatMap { prefix -> part.placeNames().map { prefix + it } }
                .filterTo(HashSet()) { term.startsWith(it) }
            if (term in prefixes) return true
            if (prefixes.isEmpty()) break
        }
    }
    return false
}

private fun String.placeNames(): Set<String> {
    val alias = when (this) {
        "内蒙古自治区" -> "内蒙古"
        "广西壮族自治区" -> "广西"
        "西藏自治区" -> "西藏"
        "宁夏回族自治区" -> "宁夏"
        "新疆维吾尔自治区" -> "新疆"
        else -> withoutAdministrativeSuffix()
    }
    return if (alias.length < 2) setOf(this) else setOf(this, alias)
}

private fun String.withoutAdministrativeSuffix(): String =
    listOf("地区", "省", "市", "县", "区", "盟", "旗").firstOrNull(::endsWith)?.let(::removeSuffix) ?: this
