package com.example.core

/**
 * Module 9: Otomatik düğüm hiyerarşisi tarama.
 * Ana metin boşsa contentDescription, alt düğümler ve üst düğümler üzerinden anlamlı etiket çıkarır.
 */
class NodeHierarchyResolver(
    private val maxDepth: Int = 4
) {
    fun resolveLabel(
        node: SemanticNode,
        customLabelLookup: (String) -> String?
    ): ResolvedLabel {
        // Module 14: User custom label takes top priority
        val custom = customLabelLookup(node.id)?.takeIf { it.isNotBlank() }
        if (custom != null) {
            return ResolvedLabel(text = custom, isCustomLabel = true, isUnlabeled = false)
        }

        // Direct text / contentDescription
        node.text?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return ResolvedLabel(text = it, isCustomLabel = false, isUnlabeled = false)
        }
        node.contentDescription?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return ResolvedLabel(text = it, isCustomLabel = false, isUnlabeled = false)
        }

        // Search children recursively
        val childText = findInChildren(node, depth = 0)
        if (!childText.isNullOrBlank()) {
            return ResolvedLabel(text = childText, isCustomLabel = false, isUnlabeled = false)
        }

        // Search parent nodes upwards
        val parentText = findInParents(node.parent, depth = 0)
        if (!parentText.isNullOrBlank()) {
            return ResolvedLabel(text = parentText, isCustomLabel = false, isUnlabeled = false)
        }

        return ResolvedLabel(text = "", isCustomLabel = false, isUnlabeled = true)
    }

    private fun findInChildren(node: SemanticNode, depth: Int): String? {
        if (depth >= maxDepth) return null
        for (child in node.children) {
            if (child.isPassword) return "Şifre alanı"
            val direct = child.text?.trim()?.takeIf { it.isNotEmpty() }
                ?: child.contentDescription?.trim()?.takeIf { it.isNotEmpty() }
            if (direct != null) return direct
            val nested = findInChildren(child, depth + 1)
            if (nested != null) return nested
        }
        return null
    }

    private fun findInParents(parent: SemanticNode?, depth: Int): String? {
        if (parent == null || depth >= maxDepth) return null
        val direct = parent.contentDescription?.trim()?.takeIf { it.isNotEmpty() }
            ?: parent.text?.trim()?.takeIf { it.isNotEmpty() }
        if (direct != null) return direct
        return findInParents(parent.parent, depth + 1)
    }

    data class ResolvedLabel(
        val text: String,
        val isCustomLabel: Boolean,
        val isUnlabeled: Boolean
    )
}
