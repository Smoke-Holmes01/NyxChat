package io.nyxchat.android

// "main" is the permanent assistant. Its catalog survives deleting the assistant
// that created a skill or logged in. Call inside a Room transaction on engine.serial.
// The engine consumes snapshots so a changed tool invalidates pending approval.
internal fun Store.publishExtensions(next: Assistant, disconnect: String? = null) {
    val before = assistant(next.id) ?: throw Problem("助手已删除")
    val skills = next.skills()
    val servers = next.servers()
    val oldSkillIds = before.skills().map { it.id }.toSet()
    val oldServerIds = before.servers().map { it.id }.toSet()
    for (owner in allAssistants()) {
        if (owner.id == next.id) {
            put(next)
            continue
        }
        val oldSkills = owner.skills().associateBy { it.id }
        val oldServers = owner.servers().associateBy { it.id }
        val updated = owner.skills(skills.map { it.copy(enabled = oldSkills[it.id]?.enabled == true) } +
            oldSkills.values.filter { it.id !in oldSkillIds && skills.none { s -> s.id == it.id } })
            .servers(servers.map { it.copy(enabled = it.id != disconnect && oldServers[it.id]?.enabled == true) } +
                oldServers.values.filter { it.id !in oldServerIds && servers.none { s -> s.id == it.id } })
        if (updated != owner) put(updated)
    }
}

private fun uniqueLabel(original: String, names: Collection<String>, max: Int): String {
    if (original !in names) return original
    var suffix = 2
    while (true) {
        val tail = " ($suffix)"
        val candidate = original.take(max - tail.length) + tail
        if (candidate !in names) return candidate
        suffix++
    }
}

// Merge pre-0.9.5 catalogs without combining same-name accounts or overwriting
// independently edited copies. Validate the whole union before committing.
internal fun Store.prepareExtensions() {
    val owners = allAssistants().sortedBy { it.id != "main" }
    val skills = linkedMapOf<String, SkillPack>()
    val servers = linkedMapOf<String, McpServer>()
    val normalized = owners.map { owner ->
        val items = owner.skills().map { old ->
            val item = old.copy(enabled = false)
            if (skills[old.id] == item) old else {
                val id = if (old.id in skills) uid() else old.id
                val name = uniqueLabel(old.name, skills.values.map { it.name }, 64)
                item.copy(name = name, id = id).also { skills[id] = it }.copy(enabled = old.enabled)
            }
        }
        val hosts = owner.servers().map { old ->
            val item = old.copy(enabled = false)
            val prior = servers[old.id]
            // Restoring a ZIP re-encrypts the same header separately for each row.
            val same = prior == item || (prior != null && prior.copy(headers = item.headers) == item &&
                prior.credentials(true).headers == item.credentials(true).headers)
            if (same) old else {
                val id = if (old.id in servers) uid() else old.id
                val name = uniqueLabel(old.name, servers.values.map { it.name }, 60)
                var host = item.copy(name = name, id = id)
                if (id != old.id && old.headers.isNotEmpty()) {
                    host = host.copy(headers = Vault.seal(Vault.open(old.headers, old.binding), host.binding))
                }
                old.loginId?.let { login ->
                    this.login(login, owner.id)?.takeIf { owner.id != "main" }?.let { row ->
                        val secret = Vault.open(row.sealed, old.aad(owner.id, login))
                        removeLogin(login, owner.id)
                        addLogin(McpLogin(login, "main", Vault.seal(secret, host.aad("main", login))))
                    }
                }
                servers[id] = host
                host.copy(enabled = old.enabled)
            }
        }
        Triple(owner, items.filter { it.enabled }.map { it.id }.toSet(), hosts.filter { it.enabled }.map { it.id }.toSet())
    }
    for ((owner, enabledSkills, enabledHosts) in normalized) {
        val next = owner.skills(skills.values.map { it.copy(enabled = it.id in enabledSkills) })
            .servers(servers.values.map { it.copy(enabled = it.id in enabledHosts) })
        if (next != owner) put(next)
    }
}
