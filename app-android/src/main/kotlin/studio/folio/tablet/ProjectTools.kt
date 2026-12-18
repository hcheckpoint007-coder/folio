package studio.folio.tablet

import android.widget.CheckBox
import folio.*
import folio.assistant.*

internal fun MainActivity.projectAssistant() = saved {
    val origin = doc
    if (origin.localOnly) { notice("Project retrieval is disabled for private documents."); return@saved }
    fun review(tag: String) {
        work({ projectNotes(origin,store.list(),tag) }) { notes ->
            if (notes.isEmpty()) { notice("No matching project notes."); return@work }
            fun remove(targets: List<Doc>) {
                dialog("Move to Trash?",label("Remove ${targets.size} notes from active use. History and backups remain recoverable."),"Move") {
                    work({
                        for (item in targets) if (store.get(item.id)==item)
                            store.save(item.copy(deleted=true),item)
                    }) { refresh(); notice("Check Trash for removed notes.") }
                }
            }
            val actions = notes.map { note ->
                note.title to {
                    val menu = mutableListOf<Pair<String,()->Unit>>()
                    menu.add("Open and edit" to { open(note,offset=0) })
                    if (tag == MEMORY) menu.add("Ask using this note" to {
                        if (origin === doc) services.ask(origin,note.text,contextNote=note)
                    })
                    menu.add((if (tag==MEMORY) "Forget" else "Move to Trash") to { remove(listOf(note)) })
                    choices(note.title,menu)
                    Unit
                }
            }.toMutableList()
            actions.add((if (tag==MEMORY) "Forget all" else "Clear generated history") to { remove(notes) })
            choices(if (tag==MEMORY) "Project memory" else "Generated history",actions)
        }
    }
    choices("Project assistant",listOf(
        "Find and compare passages" to { comparePassages(origin) },
        "Remember a project note" to {
            val entry = field("Your reviewed note",multi=true)
            dialog("Save memory",entry,"Save with source link") {
                val value = entry.text.toString().trim()
                if (value.isNotBlank() && doc === origin)
                    create(Doc(title=value.lineSequence().first().take(70),project=origin.project,notebook="Memory",
                        tags=listOf(MEMORY),text=value+"\n\n[Source](folio://doc/${origin.id})"))
            }
        },
        "Review project memory" to { review(MEMORY) },
        "Generated history" to { review(GENERATED) },
        "Rebuild search index" to { work({ store.rebuildIndex() }) { notice("Search index rebuilt on this tablet.") } }
    ))
}

private fun MainActivity.comparePassages(origin: Doc) {
    val field = field("Search saved excerpts or leave blank")
    dialog("Find passages",field,"Find") {
        val query = field.text.toString()
        work({ sourceChoices(origin,store.list(),query) }) { matches ->
            if (matches.isEmpty()) { notice("No matching excerpts in this project."); return@work }
            val box = column()
            val summary = label("Choose up to 24 excerpts · 12,000 characters total",14,colors.soft).apply {
                accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            box.mount(summary,FILL)
            var selected = 0
            var length = 0
            val checks = matches.map { choice ->
                CheckBox(this).apply {
                    text = listOf(choice.source.title,choice.passage.label,choice.passage.role).joinToString(" · ")
                    setTextColor(colors.accent)
                    minHeight = dp(48)
                    box.mount(this,FILL)
                    box.mount(label(choice.passage.quote, 16).apply {
                        setPadding(dp(32),0,0,dp(16))
                    },FILL)
                    setOnCheckedChangeListener { _, checked ->
                        val change = if (checked) 1 else -1
                        selected += change
                        length += change * choice.passage.quote.length
                        val total = length + 2 * maxOf(selected - 1, 0)
                        summary.text = getString(R.string.assistant_scope_count, selected, total)
                        summary.setTextColor(if (selected > 24 || total > 12000) colors.warn else colors.soft)
                    }
                }
            }
            dialog("Choose sources to compare",box,"Review") {
                val picked = matches.filterIndexed { i,_ -> checks[i].isChecked }.map { it.passage }
                val text = picked.joinToString("\n\n") { it.quote }
                if (picked.size !in 1..24 || text.length>12000) notice("Select 1–24 excerpts totaling at most 12,000 characters.")
                else if (origin === doc) services.ask(origin.copy(excerpts=picked),text,requireSources=true,
                    passageLabels=matches.filterIndexed { i,_ -> checks[i].isChecked }.map { c ->
                        listOf(c.source.title,"p. ${c.passage.label}",c.passage.role).joinToString(" · ") })
            }
        }
    }
}
