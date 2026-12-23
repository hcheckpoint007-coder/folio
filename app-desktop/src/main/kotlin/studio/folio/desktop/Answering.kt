package studio.folio.desktop

import folio.Revision
import folio.research.compared
import folio.research.concluding
import folio.research.correcting
import folio.research.opening
import folio.research.prediction
import folio.research.withoutHeld

import folio.Doc
import folio.Kind
import folio.answer.*
import folio.answer.Answer
import folio.answer.Page
import folio.answer.Source
import folio.assistant.*
import folio.research.inquire
import folio.uid
import kotlinx.serialization.json.*
import java.io.File

/**
 * Answers for the Mac app, as documents it can draw: sections with their checks, their proposals and where they were kept.
 * The documents, the limits and the rules are the ones the tablet uses. Nothing here writes into a note; the app puts what it
 * is handed at the caret, where its own Undo takes it back.
 */
internal class Answering(profile: File, private val library: Library) {
    interface Library { fun doc(id: String): Doc; fun passage(id: String): Pair<Doc, folio.Excerpt>?; fun all(): List<Doc>; fun head(id: String): String?; fun locked(project: String): Boolean; /** When it came into this library. */ fun since(id: String): Long?; fun history(id: String): List<Revision>; fun save(next: Doc, base: Doc?): JsonObject; /** All of it or nothing. Answers with the last of [changes], or with [fresh]. */ fun save(changes: List<Pair<Doc, Doc>>, fresh: Doc?): JsonObject }
    private val left = LeftOut(File(profile, "answers.left")); private val shelf = Shelf(File(profile, "answers")); private val purse = Purse(File(profile, "answers.purse")); private val reachFile = File(profile, "answers.reach")
    init { Assistant.keepPrices(File(profile, "answers.prices")) }
    /** A document that cannot be found is treated as private. */
    private fun closed(id: String) = runCatching { library.doc(id) }.getOrNull()?.let { it.localOnly || it.deleted || library.locked(it.project) } ?: true
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.must(k: String) = s(k) ?: throw Refused("Missing $k", "request")
    private fun JsonObject.l(k: String) = (this[k] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
    private var reach: Reach
        get() = Reach.entries.firstOrNull { it.name == reachFile.takeIf { f -> f.isFile }?.readText()?.trim() } ?: Reach.BALANCED
        set(v) { reachFile.parentFile?.mkdirs(); reachFile.writeText(v.name) }

    /** What the app asks about. "from" names every note the selection was taken from; its privacy counts like this note's. */
    private inner class About(p: JsonObject) {
        val doc = library.doc(p.must("id")); val text = p.s("selection").orEmpty().trim(); val png = p.s("png"); val question = p.s("question").orEmpty().ifBlank { "Explain" }
        val depth = p.s("depth")?.let { d -> Depth.entries.firstOrNull { it.name == d } } ?: Depth.GLANCE
        val talk = p.s("talk").orEmpty(); val web = p.s("web") == "true" && p.s("provider") == Provider.ROUTER.name
        /** Where the words were selected: in this note, or in one that stands beside it. */
        private val place = p.s("selected")?.let { library.doc(it) } ?: doc; private val page = p.s("page")?.toIntOrNull()
        val sources: List<Source> = buildList {
            // The words of a paper are evidence and lead back to their page. One's own words are neither.
            if (text.isNotEmpty()) add(if (place.kind == Kind.PDF && p.s("hand") != "true") Source("", text, folio.research.citeLabel(place) + page?.let { ", p. ${it + 1}" }.orEmpty(), place.id, library.head(place.id).orEmpty(), page = page) else Source("", text, "${place.title}, what you selected", place.id, own = true))
            for (id in p.l("excerpts")) { val (d, e) = library.passage(id) ?: throw Refused("A passage is not in the library any more.", "missing"); add(Source("", e.quote, folio.research.citeLabel(d) + ", p. ${e.label}", d.id, library.head(d.id).orEmpty(), e.id, e.page)) }
            p.s("memory")?.let { id -> library.doc(id).let { d -> add(Source("", d.text, "${d.title}, your project note", d.id, library.head(d.id).orEmpty())) } }
        }.mapIndexed { i, x -> x.copy(alias = "E${i + 1}") }
        /** Everything it is made from: the notes named by the app, its sources, and what earlier answers in this conversation came from. */
        val from = (p.l("from") + doc.id + sources.map { it.doc } + p.l("said").flatMap { shelf.get(it)?.grounds ?: setOf("gone") }).filter { it.isNotEmpty() }.distinct()
        val private = from.any(::closed)
        init { if (text.length > 32_000 || sources.sumOf { it.text.length } > 48_000) throw Refused("This is too much for one question. Select less, or leave out a passage.", "long") }
        fun prompt() = Prompt.ask(question, depth, sources, png != null, talk, web)
    }
    /** Looked at before it goes, while it comes and when it ends. */
    private fun allowed(from: Collection<String>, used: List<Source>, cloud: Boolean): Boolean = (!cloud || Outside.allowed) && (from + used.map { it.doc }).filter { it.isNotEmpty() }.distinct().all { id -> runCatching { library.doc(id) }.getOrNull()?.let { !it.deleted } == true && (!cloud || !closed(id)) } &&
        used.all { it.head.isEmpty() || library.head(it.doc) == it.head }

    // ---- On this Mac

    fun look(p: JsonObject): JsonObject {
        if (p.s("before") == "true") { val d = library.doc(p.must("id")); val x = before(d, library.all(), library.since(d.id) ?: System.currentTimeMillis(), library::history); shelf.save(x); return view(x) }
        val a = About(p); val q = listOf(a.question.takeIf { it.length > 12 }.orEmpty(), a.text.take(400)).filter { it.isNotBlank() }.joinToString(" ").ifBlank { a.question }; val all = library.all()
        val found = Local.answer(inquire(q, all, a.private).copy(question = a.question), a.doc, library.head(a.doc.id).orEmpty(), { library.head(it) }, left.keys(a.doc.project)).copy(about = a.text.take(2000), from = a.from)
        shelf.save(found); return view(found)
    }

    // ---- Asking a model

    private fun route(p: Provider, model: String) = when (p) { Provider.CHATGPT -> "ChatGPT plan · $model"; Provider.ROUTER -> "OpenRouter · $model"; Provider.CLAUDE -> "Claude · $model"; Provider.OLLAMA -> "On this Mac · $model"; else -> "${p.title} · $model" }
    private fun owner(p: Provider) = when (p) { Provider.CHATGPT -> "ChatGPT"; Provider.ROUTER -> "OpenRouter"; Provider.CLAUDE -> "Claude"; Provider.OPENAI -> "OpenAI"; Provider.OLLAMA -> "Ollama"; else -> p.title }
    private class Cost(val most: Nano?, val plan: Boolean, val words: String)
    private fun cost(p: Provider, model: String, out: Prompt, picture: Boolean, web: Boolean = false): Cost = when {
        p == Provider.CHATGPT -> Cost(null, true, "uses your plan"); !p.cloud -> Cost(0, false, "on this Mac")
        else -> { val price = if (p == Provider.ROUTER) Assistant.prices[model] ?: if (model == "openrouter/free" || model.endsWith(":free")) Price("0", "0") else null else null
            val most = (if (web) price?.copy(search = "0.05") else price)?.most(out.shown.toByteArray().size + Prompt.SYSTEM.length + 400, REPLY, if (picture) 1 else 0, if (web) 1 else 0); Cost(most, false, if (most == null) "cost not known" else if (most == 0L) "free" else "up to ${Purse.dollars(most)}") }
    }
    /** What would be sent and what it can cost, word for word, before anything is. */
    fun sends(p: JsonObject): JsonObject { val how = Provider.valueOf(p.must("provider")); val model = p.s("model").orEmpty(); val a = About(p); val old = p.s("answer")?.let(shelf::get)
        val out = if (p.s("revise") == "true") Prompt.revise(a.text, a.sources.filter { !it.own }) else if (old == null) a.prompt() else { val s = p.s("section")?.let { old[it] }; if (s == null) Prompt.onward(old) else Prompt.again(old, s, Rework.valueOf(p.must("how"))) }; val two = reach == Reach.DEEP && old == null && how.cloud && p.s("revise") != "true"
        val first = cost(how, model, out, old == null && a.png != null, old == null && a.web)
        // Deep asks twice. The second request reads at most the answer and the same passages again.
        val c = if (!two || first.plan || first.most == null) first else cost(how, model, Prompt("x".repeat(40_000), out.material), false).let { x -> if (x.most == null) x else (first.most + x.most).let { Cost(it, false, if (it == 0L) "free" else "up to ${Purse.dollars(it)}") } }
        return buildJsonObject { put("text", out.shown); put("cost", c.words); put("to", route(how, model)); put("known", c.plan || c.most != null || purse.allows(owner(how))); put("prices", c.most == null && !c.plan && how == Provider.ROUTER && Assistant.prices.isEmpty()); put("reach", reach.name); put("private", a.private || old?.grounds.orEmpty().any(::closed)); put("two", two) } }

    fun ask(p: JsonObject, cancel: Cancel, part: (JsonObject) -> Unit): JsonObject {
        val how = Provider.valueOf(p.must("provider")); val model = p.s("model").orEmpty(); val key = p.s("key").orEmpty(); val about = About(p); val old = p.s("answer")?.let { shelf.get(it) ?: throw Refused("This answer is not here any more.", "missing") }
        val from = about.from + old?.grounds.orEmpty()
        if (how.cloud && from.any(::closed)) throw Refused("This note stays on this Mac, so it is not sent to any AI service.", "private")
        if (how.cloud && reach == Reach.LOCAL) throw Refused("Folio is set to use only what is on this Mac. You can change that in Settings.", "local")
        val route = route(how, model); val began = System.currentTimeMillis(); val revising = p.s("revise") == "true"; if (revising && about.text.isBlank()) throw Refused("Select a paragraph first.", "request")
        val day = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))
        fun once(out: Prompt, png: String?, used: List<Source>, grow: (String) -> Answer, web: ((String, List<Source>) -> Answer)? = null, done: (String) -> Answer): Answer {
            if (!allowed(from, used, how.cloud)) throw Refused("What you asked about has changed or is private now. Select it again.", "stale")
            val c = cost(how, model, out, png != null, web != null); val id = uid(); val start = System.currentTimeMillis()
            try { purse.reserve(id, owner(how), model, c.most, c.plan) } catch (e: OverLimit) { throw Refused(e.message!!, if (c.most == null && !c.plan) "unpriced" else "limit") }
            val text = StringBuilder(); var drawn = 0L; val pages = java.util.Collections.synchronizedList(ArrayList<Page>()); fun shown(t: String): Answer = if (web == null) grow(t) else Web.sources(pages.toList(), used.size + 1, day).let { web(Web.cite(t, it), it) }
            val watch = Watch(cancel) { allowed(from, used, how.cloud) }
            try {
                val request = Request(selection = out.material, question = out.question, provider = how, model = model, png = png, maxTokens = REPLY, localOnly = from.any(::closed), document = true, web = web != null, neverSpend = p.s("neverSpend") != "false")
                val end = Assistant.run(request, key, cancel, arrived = { watch.passes() }, found = { pages += it }) { if (watch.passes()) { text.append(it); val now = System.currentTimeMillis(); if (!revising && now - drawn > 110) { drawn = now; part(buildJsonObject { put("answer", view(shown(text.toString()), true)) }) } } }
                if (watch.ended || !allowed(from, used, how.cloud)) throw Refused("What you asked about has changed or is private now. Select it again.", "stopped")
                purse.done(id, end.usage.cost?.let(Purse::nano), end.usage.input, end.usage.output, System.currentTimeMillis() - start); return if (web == null) done(end.text) else shown(end.text).let { x -> x.copy(finish = Finish.WHOLE, sections = x.sections.map { it.copy(cut = false) }) }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - start
                // Turned down before any work it cost nothing, and not sent it cost nothing. Anything else may have been charged.
                runCatching { if (e is TurnedDown) purse.refused(id, ms) else if (e is Outside.NotAllowed || e is folio.assistant.Held || e is IllegalArgumentException) purse.free(id) else purse.unknown(id, ms) }
                // What had come in is kept and marked as broken off. It was paid for.
                // One section that did not come leaves its answer as it was.
                if (text.isNotEmpty() && e !is Refused && p.s("section") == null && !revising) { val broken = shown(text.toString()).copy(finish = Finish.STOPPED); shelf.save(broken); part(buildJsonObject { put("answer", view(broken)) }) }
                throw if (watch.ended) Refused("Stopped: this may no longer be sent to an AI service.", "stopped") else e
            }
        }
        // A paragraph comes back to be compared word by word. It is no answer and is kept nowhere.
        if (revising) { val used = about.sources.filter { !it.own }; val none = Answer(uid(), "", doc = about.doc.id); var said = ""; once(Prompt.revise(about.text, used), null, used, { none }) { said = it; none }; return buildJsonObject { put("text", said.trim().removeSurrounding("\"")); put("route", route) } }
        if (old != null) {
            val s = p.s("section")?.let { old[it] ?: throw Refused("This section is not here any more.", "missing") }
            // What was changed while this was on its way stays changed.
            fun now() = shelf.get(old.id) ?: old
            val first = old.next
            val next = if (s == null) once(Prompt.onward(old), null, old.sources, { now().resumed(it, false, began, first, route) }) { now().resumed(it, true, began, first, route).copy(finish = Finish.WHOLE) }
                else { val r = Rework.valueOf(p.must("how")); once(Prompt.again(old, s, r), null, old.sources, { old }) { now().propose(s.id, Reader.read(it).blocks, r.why, began, route = route) } }
            shelf.save(next); return view(next)
        }
        val k = Shelf.key(about.doc.id, Shelf.question(about.question), about.depth.name, about.text, about.png.orEmpty(), about.sources.joinToString("\u0001") { it.doc + it.head + it.text }, route, about.talk, if (about.web) "web" else "")
        if (p.s("fresh") != "true") shelf.same(k)?.let { purse.again(owner(how), model); return view(it, again = true) }
        val a = Answer(uid(), about.question, about.depth, about.doc.id, library.head(about.doc.id).orEmpty(), about.sources, route = route, made = began, finish = Finish.STOPPED, about = about.text.take(2000), key = k, from = about.from)
        var whole = once(about.prompt(), about.png, about.sources, { a.reading(it, false, began) }, if (about.web) { t, found -> a.copy(sources = about.sources + found).reading(t, false, began) } else null) { a.reading(it, true, began).copy(finish = Finish.WHOLE) }; shelf.save(whole)
        if (reach == Reach.DEEP && how.cloud) { part(buildJsonObject { put("answer", view(whole, true)); put("says", "Second of two requests: what speaks against this") }); val first = whole; val at = first.next
            whole = once(Prompt.against(first), null, first.sources, { first.resumed(it, false, began, at) }) { first.resumed(it, true, began, at) }; shelf.save(whole) }
        return view(whole)
    }

    // ---- Reading and changing

    internal fun known(id: String): Answer? = shelf.get(id)
    private fun get(p: JsonObject) = shelf.get(p.must("answer")) ?: throw Refused("This answer is not here any more.", "missing")
    fun open(p: JsonObject) = view(get(p), again = true)
    fun earlier(p: JsonObject) = buildJsonObject { runCatching { shelf.prune { id -> runCatching { library.doc(id) }.isSuccess } }; putJsonArray("items") { for (a in shelf.of(p.must("id")).take(12)) addJsonObject { put("id", a.id); put("title", a.title); put("depth", a.depth.title); put("route", a.route); put("made", a.made) } } }
    fun change(p: JsonObject): JsonObject {
        val a = get(p); val id = p.s("section").orEmpty(); val now = System.currentTimeMillis()
        val next = when (p.must("do")) { "edit" -> a.edit(id, p.must("text"), now); "take" -> a[id]?.waiting?.let { a.choose(id, it) } ?: a; "drop" -> a.dismiss(id); "choose" -> a.choose(id, p.must("version").toInt()); "remove" -> a.remove(id); "restore" -> a.sections.filter { it.removed }.fold(a) { x, s -> x.restore(s.id) }
            "kept" -> a.keptIn(p.l("sections"), p.must("doc"))
            // The values tried out become a version of their own, or a figure found in a source becomes a section.
            "values" -> { val b = a[id]?.now?.blocks?.getOrNull(p.must("block").toInt())?.takeIf { it.part == Part.LIVE } ?: throw Refused("This figure is not here any more.", "missing"); a.tried(b, figure(p), now) }
            "figure" -> a.adding(figure(p).block(), now)
            "column" -> a.column(id, p.must("name"), library.all().withoutHeld().filter { closed(a.doc) || !closed(it.id) }, now)
            // The passage stays in its paper. It is only not shown again for this project until it is brought back.
            "leave" -> { val x = a[id]?.let { s -> Check.cites(s.words).singleOrNull() }?.let { c -> a.sources.firstOrNull { it.alias.equals(c, true) && it.doc.isNotEmpty() && !it.own } } ?: throw Refused("This section names no passage.", "request"); left.add(library.doc(a.doc).project, x, now); a.remove(id) }
            "back" -> { left.back(library.doc(a.doc).project, p.must("key")); a } else -> throw Refused("Unknown change", "request") }
        shelf.save(next); return view(next)
    }
    /** The chosen sections as Markdown, or a new draft made of them. Words written from a private note stay out of one that syncs. */
    fun keep(p: JsonObject): JsonObject {
        val a = get(p); val ids = p.l("sections"); val from = library.doc(a.doc); val private = a.grounds.any(::closed); val model = a.shown.any { it.id in ids && it.now.by == By.MODEL }; val md = a.markdown(ids)
        p.s("into")?.let { into -> if (private && !closed(into)) throw Refused("This was made from a note kept on this Mac, so it can’t go into a note that syncs. Keep it as its own draft instead.", "private"); return buildJsonObject { put("text", md); put("tag", a.tag(ids)); put("already", a.shown.filter { it.id in ids }.all { into in it.kept }) } }
        val d = Doc(title = a.title.ifBlank { "Answer" }, kind = Kind.DRAFT, project = from.project, localOnly = private, tags = listOf(a.tag(ids)) + if (model) listOf("generated") else emptyList(), text = "# ${a.title}\n\n$md\n")
        val saved = library.save(d, null); shelf.save(a.keptIn(ids, d.id)); return saved
    }
    /** What was sent for answers, as the lines of usage.tsv: when, which service, which model, tokens in and out. One opened again was not sent. */
    fun used(): List<String> = runCatching { purse.entries() }.getOrDefault(emptyList()).filter { !it.again && it.model.isNotEmpty() && it.state != Spent.State.FREED && it.state != Spent.State.RESERVED }
        .map { "${it.at}\t${it.route}\t${it.model}\t${it.input ?: "?"}\t${it.output ?: "?"}" }
    fun limits(p: JsonObject): JsonObject {
        p.s("reach")?.let { reach = Reach.valueOf(it) }; if (p.s("one") != null) purse.setLimits(Purse.nano(p.must("one").toDouble()), Purse.nano(p.must("month").toDouble())); p.s("allow")?.let { purse.allow(owner(Provider.valueOf(it)), p.s("yes") == "true") }
        when (p.s("clear")) { "answers" -> shelf.clear(); "record" -> purse.clear() }
        val spent = runCatching { purse.spent() }.getOrNull()
        return buildJsonObject { put("reach", reach.name); putJsonArray("reaches") { for (r in Reach.entries) addJsonObject { put("id", r.name); put("title", r.title); put("says", r.says.replace("this device", "this Mac")) } }
            runCatching { purse.limits() }.getOrNull()?.let { (o, m) -> put("one", o / 1e9); put("month", m / 1e9); put("monthText", Purse.dollars(m)) }; if (spent != null) put("spent", Purse.dollars(spent)); put("answers", shelf.count)
            putJsonArray("record") { for (e in runCatching { purse.entries() }.getOrDefault(emptyList()).asReversed().take(60)) addJsonObject { put("id", e.id); put("at", e.at); put("route", e.route); put("model", e.model)
                put("cost", e.cost)
                e.input?.let { put("input", it) }; e.output?.let { put("output", it) }; e.ms?.let { put("ms", it) } } } }
    }

    // ---- For drawing

    private fun view(a: Answer, live: Boolean = false, again: Boolean = false) = buildJsonObject {
        put("unsourced", a.unsourced())
        val changed = if (live) emptySet() else a.changed { library.head(it) }; val ground = Check.ground(a)
        put("id", a.id); put("question", a.question); put("title", a.title); put("depth", a.depth.name); put("route", a.route); put("made", a.made); put("whole", a.finish == Finish.WHOLE); put("grounded", a.grounded); put("local", a.route == "On this device"); put("again", again); put("removed", a.sections.count { it.removed })
        putJsonArray("left") { if (!live && a.route == "On this device") runCatching { left.all(library.doc(a.doc).project) }.getOrDefault(emptyList()).forEach { addJsonObject { put("key", it.key); put("place", it.place); put("words", it.words) } } }
        putJsonArray("sources") { for (s in a.sources) addJsonObject { put("alias", s.alias); put("place", s.place); put("text", s.text.take(400)); put("own", s.own); put("changed", s.alias in changed); put("private", s.url.isEmpty() && closed(s.doc)); put("link", if (s.url.isNotEmpty()) Web.safe(s.url).orEmpty() else if (s.passage != null) "folio://excerpt/${s.passage}" else "folio://doc/${s.doc}") } }
        putJsonArray("sections") { a.shown.forEachIndexed { i, s -> addJsonObject {
            val growing = live && i == a.shown.lastIndex
            put("id", s.id); put("by", s.now.by.name); put("why", if (s.now.by == By.PERSON || s.shown > 0) s.now.why else ""); put("cut", s.cut && !growing); put("kept", s.kept.isNotEmpty()); put("heading", s.heading); put("plain", s.now.blocks.joinToString("\n") { Writer.plain(it) }); put("source", a.source(s.id)); putJsonArray("keptIn") { s.kept.forEach { add(it) } }
            put("makers", a.makers(a.under(s.id).map { it.id })); putJsonArray("under") { a.under(s.id).forEach { add(it.id) } }; putJsonArray("blocks") { s.now.blocks.forEach { add(draw(it)) } }
            putJsonArray("versions") { s.versions.forEachIndexed { n, v -> addJsonObject { put("why", v.why.ifEmpty { "First answer" }); put("text", v.blocks.joinToString(" ") { Writer.plain(it) }.take(90)); put("shown", n == s.shown) } } }
            if (!growing) putJsonArray("remarks") { Check.of(a, s, ground).forEach { remark(it) }; if (Check.cites(s.words).any { it in changed }) remark(Remark(Remark.Kind.TROUBLE, "The source has changed since this was written")) } else putJsonArray("remarks") { }
            s.waiting?.let { n -> putJsonObject("waiting") { put("why", s.versions[n].why); putJsonArray("blocks") { s.versions[n].blocks.forEach { add(draw(it)) } }; putJsonArray("remarks") { Check.of(a, a.choose(s.id, n)[s.id]!!, ground).filter { it.kind != Remark.Kind.OPEN }.forEach { remark(it) } } } }
        } } }
    }
    private fun JsonArrayBuilder.remark(r: Remark) = addJsonObject { put("kind", r.kind.name); put("text", r.text) }
    /** Words are cut into runs and formulas into their tree here, so that the app only has to draw. */
    private fun draw(b: Block): JsonObject = buildJsonObject {
        put("part", b.part.name); put("text", b.text); put("level", b.level); put("plain", Writer.plain(b)); put("more", b.more); if (b.part == Part.CAUTION) put("label", Writer.doubt(b))
        if (b.part == Part.EQUATION) put("math", tree(Tex.read(b.text))) else if (b.part != Part.CODE && b.text.isNotEmpty()) put("runs", runs(b.text))
        if (b.items.isNotEmpty() && b.part == Part.LIST) putJsonArray("items") { b.items.forEach { i -> addJsonObject { put("depth", i.depth); put("runs", runs(i.text)) } } }
        if (b.part == Part.TABLE) putJsonArray("rows") { b.rows.forEach { r -> addJsonArray { r.forEach { add(runs(it)) } } } }
        if (b.part == Part.CHART) putJsonObject("chart") { put("line", b.level == 1); put("unit", b.items.getOrNull(1)?.text.orEmpty()); putJsonArray("names") { b.rows[0].drop(1).forEach { add(it) } }; putJsonArray("series") { b.rows.drop(1).forEach { r -> addJsonObject { put("name", r[0]); putJsonArray("values") { r.drop(1).forEach { add(Reader.figure(it) ?: 0.0) } } } } } }
        if (b.part == Part.LIVE) Live.of(b)?.let { put("live", live(it, it)) }
        if (b.part == Part.DIAGRAM) { val l = Layers(b); putJsonObject("diagram") { putJsonArray("names") { l.names.forEach { add(it) } }; putJsonArray("rows") { l.rows.forEach { r -> addJsonArray { r.forEach { add(it) } } } }; putJsonArray("arrows") { l.arrows.forEach { (x, y, w) -> addJsonObject { put("from", x); put("to", y); put("says", w) } } } } }
    }
    /** Two wordings of one passage, change by change, and how it reads with the chosen ones. */
    fun reword(p: JsonObject): JsonObject { val r = folio.research.Rewording(p.must("old"), p.s("new").orEmpty()); val takes = if (p["takes"] == null) r.safe else p.l("takes").map { it.toInt() }.toSet()
        return buildJsonObject { putJsonArray("changes") { r.changes.forEachIndexed { i, c -> addJsonObject { put("old", c.old); put("new", c.new); put("take", i in takes); putJsonArray("loses") { c.loses.forEach { add(it) } } } } }; put("result", r.with(takes)) } }
    /** Chosen sections as a file that can be checked without Folio. Without a [path] it only says what would leave. */
    fun export(p: JsonObject): JsonObject { val a = get(p); val all = library.all().associateBy { it.id }; fun named(s: Source) = all[s.doc]?.let { d -> folio.research.citeLabel(d) + (s.page?.let { ", p. ${it + 1}" } ?: "") } ?: s.place
        val r = try { Reasoning.of(a, p.l("sections"), ::named, ::closed, if (p.s("quotes") == "true") a.sources.filter { !it.own }.map { it.alias }.toSet() else emptySet(), a.changed { library.head(it) }) } catch (e: folio.compute.Refused) { throw Refused(e.why, "private") }
        p.s("path")?.let { to -> val file = File(to); val ready = File.createTempFile("reasoning", null, file.absoluteFile.parentFile); try { ready.outputStream().use { r.write(it) }; java.nio.file.Files.move(ready.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) } finally { ready.delete() } }
        return buildJsonObject { putJsonArray("leaves") { r.inventory.forEach { add(it) } } } }
    // ---- What was expected before a result was opened

    fun holdable(p: JsonObject): JsonObject { val d = library.doc(p.must("id")); return buildJsonObject { putJsonArray("items") { folio.research.holdable(library.all(), d.localOnly, d.project).take(80).forEach { (l, n) -> addJsonObject { put("link", l); put("name", n) } } } } }
    fun expect(p: JsonObject): JsonObject { val here = library.doc(p.must("id")); val names = folio.research.holdable(library.all(), true, here.project).toMap(); fun pairs(k: String) = p.l(k).map { it to (names[it] ?: throw Refused("This passage is not in the library any more.", "missing")) }
        val held = pairs("held"); val papers = held.mapNotNull { (l, _) -> val id = l.substringAfterLast('/'); library.all().firstOrNull { d -> d.id == id || d.excerpts.any { it.id == id } } }; fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val d = try { folio.research.prediction(p.s("words").orEmpty(), p.s("about").orEmpty(), p.s("mind").orEmpty(), pairs("rests"), held, papers.mapNotNull { library.since(it.id) }.minOrNull()?.let(::day), java.time.LocalDate.now(), here.project, here.localOnly || papers.any { closed(it.id) }) } catch (e: IllegalArgumentException) { throw Refused(e.message!!, "request") }
        return library.save(d, null) }
    /** The state of an expectation in [text], the words on screen. With something to do it gives back the new words; the editor puts them in, so that Undo takes them back. */
    fun expected(p: JsonObject): JsonObject { val d = library.doc(p.must("id")).let { it.copy(text = p.s("text") ?: it.text) }; if (d.prediction() == null) return buildJsonObject { put("none", true) }; val today = java.time.LocalDate.now(); val why = p.s("why").orEmpty()
        val next = try { when (p.s("do")) { null -> d; "open" -> d.opening(today, ""); "mind" -> d.concluding(p.s("yes") == "true", why); "correct" -> d.correcting(today, why); else -> throw Refused("Unknown change", "request") } } catch (e: IllegalArgumentException) { throw Refused(e.message!!, "request") }
        val c = next.compared(library.all())!!; val x = c.prediction; return buildJsonObject { put("none", false); put("text", next.text); put("words", x.words); put("about", x.about); put("mind", x.mind); put("written", x.written.toString()); x.had?.let { put("had", it.toString()) }; x.opened?.let { put("opened", it.toString()) }; x.changed?.let { put("changed", it) }; put("why", x.why); put("result", c.result); put("verdict", c.verdict)
            putJsonArray("places") { c.places.forEach { (l, n) -> addJsonObject { put("link", l); put("name", n) } } }; putJsonArray("corrections") { x.corrections.forEach { (t, w) -> addJsonObject { put("day", t.toString()); put("text", w) } } } } }
    private fun figure(p: JsonObject): Live = try { Live.read(p.must("kind"), p.must("text").lines()) } catch (e: folio.compute.Refused) { throw Refused(e.why, "figure") }
    /** A figure with one value changed, worked out here for every place a slider stops at. Nothing is stored. */
    fun figures(p: JsonObject): JsonObject { p.s("found")?.let { t -> return buildJsonObject { putJsonArray("items") { for (l in Live.found(t)) add(live(l, l)) } } }
        val start = figure(p); var now = p.s("now")?.let { try { Live.read(start.kind, it.lines()) } catch (e: folio.compute.Refused) { throw Refused(e.why, "figure") } } ?: start
        try { p.s("name")?.let { now = now.with(it, Live.number(p.must("value"))) }; p.s("zoom")?.let { now = now.zoomed(it == "in") } } catch (e: folio.compute.Refused) { throw Refused(e.why, "figure") }; return live(now, start) }
    /** A figure out of words that are there, as an answer of its own. */
    fun drawing(p: JsonObject): JsonObject { val l = figure(p); val d = library.doc(p.must("id")); val a = Live.answer(l, uid(), l.name, d.id, "On this device", System.currentTimeMillis()).copy(head = library.head(d.id).orEmpty(), about = p.s("selection").orEmpty().take(2000), from = (p.l("from") + d.id).distinct()); shelf.save(a); return view(a) }
    private fun live(l: Live, start: Live): JsonObject = buildJsonObject { val d = l.drawn; fun axis(a: Live.Axis) = buildJsonObject { put("low", a.low); put("high", a.high); put("words", a.words); putJsonArray("ticks") { a.ticks.forEach { add(it) } }; putJsonArray("labels") { a.ticks.forEach { add(a.label(it)) } } }
        put("kind", l.kind); put("title", l.title); put("offer", l.offer); put("text", l.block().text); put("spoken", d.spoken); put("percent", d.percent); put("zooms", l.zoomed(true) !== l); if (l.tex.isNotBlank()) put("math", tree(Tex.read(l.tex)))
        putJsonArray("controls") { for (c in l.controls) addJsonObject { put("name", c.name); put("label", c.label); put("value", c.value.double()); put("exact", Live.say(c.value, 6).removePrefix("≈ ")); put("low", c.low.double()); put("high", c.high.double()); put("step", c.step.double()) } }
        putJsonArray("tracks") { for (t in d.tracks) addJsonObject { put("name", t.name); putJsonArray("x") { t.points.forEach { add(it.first) } }; putJsonArray("y") { t.points.forEach { p -> p.second?.let { add(it) } ?: add(JsonNull) } } } }
        putJsonArray("marks") { for (m in d.marks) addJsonObject { put("x", m.x); put("y", m.y); put("words", m.words) } }; putJsonArray("names") { d.names.forEach { add(it) } }; put("across", axis(d.across)); put("up", axis(d.up)); putJsonArray("table") { d.table.forEach { r -> addJsonArray { r.forEach { add(it) } } } }
        val moved = if (l === start) emptySet() else l.changed(start); putJsonArray("says") { (d.says + d.warns).forEachIndexed { i, t -> addJsonObject { put("text", t); put("moved", i in moved); put("limit", i >= d.says.size) } } } }
    private fun folio.compute.Exact.double() = decimal(java.math.MathContext.DECIMAL64).toDouble()
    private fun runs(t: String) = buildJsonArray { for (r in Reader.runs(t)) addJsonObject { put("t", r.text); if (r.bold) put("b", true); if (r.italic) put("i", true); if (r.code) put("c", true); if (r.cites.isNotEmpty()) putJsonArray("cite") { r.cites.forEach { add(it) } }; if (r.math) { put("m", tree(Tex.read(r.text))); put("t", Tex.plain(r.text)) } } }
    private fun tree(t: Tex): JsonObject = buildJsonObject { when (t) {
        is Tex.Word -> { put("k", "w"); put("t", t.text); put("f", t.face.name) }; is Tex.Space -> { put("k", "s"); put("w", t.ems) }; is Tex.Row -> { put("k", "r"); putJsonArray("of") { t.of.forEach { add(tree(it)) } } }
        is Tex.Over -> { put("k", "f"); put("a", tree(t.top)); put("b", tree(t.under)) }; is Tex.Root -> { put("k", "q"); put("a", tree(t.of)); t.index?.let { put("b", tree(it)) } }
        is Tex.Script -> { put("k", "x"); put("a", tree(t.base)); t.up?.let { put("up", tree(it)) }; t.down?.let { put("down", tree(it)) }; put("beside", t.beside) }
        is Tex.Fence -> { put("k", "p"); put("open", t.open); put("close", t.close); put("a", tree(t.of)) }; is Tex.Mark -> { put("k", "m"); put("t", t.sign); put("a", tree(t.of)) }
        is Tex.Grid -> { put("k", "g"); put("open", t.open); put("close", t.close); put("aligned", t.aligned); putJsonArray("rows") { t.rows.forEach { r -> addJsonArray { r.forEach { add(tree(it)) } } } } } } }
    private companion object { const val REPLY = 6000 }
}
