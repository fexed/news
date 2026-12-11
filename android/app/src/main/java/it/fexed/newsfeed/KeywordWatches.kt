package it.fexed.newsfeed

internal fun hasWatchedKeyword(title: String, keywords: Collection<String>): Boolean =
    keywords.any { it.isNotBlank() && title.contains(it, ignoreCase = true) }

internal fun keywordAlreadyWatched(keyword: String, keywords: Collection<String>): Boolean =
    keywords.any { it.equals(keyword.trim(), ignoreCase = true) }
