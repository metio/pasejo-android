// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.widget.RemoteViews

/** One form, read from the structure the autofill framework passed. */
data class Form(val targets: Targets<AutofillId>, val caller: Caller)

/**
 * One view of an autofill structure, without Android types; `id` is set
 * for text fields, and `text` holds what a text field contains.
 */
data class Node<Id>(
    val id: Id? = null,
    val info: FieldInfo = FieldInfo(),
    val webDomain: String? = null,
    /** The scheme of the page `webDomain` names; `null` when the platform reports none. */
    val webScheme: String? = null,
    val children: List<Node<Id>> = emptyList(),
    val text: String? = null,
)

/** The fields of one form and the web domain and scheme they were reported under. */
data class Found<Id>(val targets: Targets<Id>, val webDomain: String?, val webScheme: String?)

/** The login a save request carries: its form, and what the username and password fields hold. */
data class Login<Id>(val found: Found<Id>, val username: String?, val password: String?)

/** Reads forms and callers out of autofill structures. */
object Forms {
    /**
     * The fields to fill and their web domain and scheme. Every field
     * takes the domain and scheme of its nearest node that reports a
     * domain, so a frame from another site keeps its own; a form whose
     * fields come from different domains, or from one domain on different
     * schemes, is not filled.
     */
    fun <Id> find(roots: List<Node<Id>>): Found<Id>? {
        val fields = mutableListOf<Pair<Id, FieldInfo>>()
        val sites = HashMap<Id, Pair<String?, String?>>()
        fun visit(node: Node<Id>, inherited: Pair<String?, String?>) {
            val site = if (node.webDomain != null) node.webDomain to node.webScheme else inherited
            node.id?.let { id ->
                fields += id to node.info
                sites[id] = site
            }
            node.children.forEach { visit(it, site) }
        }
        roots.forEach { visit(it, null to null) }
        val targets = Targets.pick(fields) ?: return null
        val chosen = targets.ids.map { sites.getValue(it) }.toSet()
        val (domain, scheme) = chosen.singleOrNull() ?: return null
        return Found(targets, domain, scheme)
    }

    /**
     * The login of a save request whose structures are `structures`, oldest
     * first: the form of the last one, with each of its fields holding the
     * latest text any structure reported for it. A form that spreads over
     * several screens keeps the username typed on an earlier one.
     */
    fun <Id> login(structures: List<List<Node<Id>>>): Login<Id>? {
        val found = structures.lastOrNull()?.let(::find) ?: return null
        val texts = HashMap<Id, String>()
        fun visit(node: Node<Id>) {
            val id = node.id
            val text = node.text
            if (id != null && !text.isNullOrEmpty()) texts[id] = text
            node.children.forEach(::visit)
        }
        structures.forEach { roots -> roots.forEach(::visit) }
        return Login(found, found.targets.username?.let(texts::get), found.targets.password?.let(texts::get))
    }

    fun read(context: Context, structure: AssistStructure): Form? {
        val packageName = callerOf(context, structure) ?: return null
        val found = find(roots(structure)) ?: return null
        return Form(found.targets, Caller(packageName, certificates(context, packageName), found.webDomain, found.webScheme))
    }

    /** The caller and login of a save request's structures, oldest first; see [login]. */
    fun readLogin(context: Context, structures: List<AssistStructure>): Pair<Caller, Login<AutofillId>>? {
        val packageName = structures.lastOrNull()?.let { callerOf(context, it) } ?: return null
        val login = login(structures.map(::roots)) ?: return null
        return Caller(packageName, certificates(context, packageName), login.found.webDomain, login.found.webScheme) to login
    }

    /** The package that shows `structure`, or `null` for pasejo's own screens. */
    private fun callerOf(context: Context, structure: AssistStructure): String? =
        structure.activityComponent.packageName.takeIf { it != context.packageName }

    private fun roots(structure: AssistStructure) =
        (0 until structure.windowNodeCount).map { node(structure.getWindowNodeAt(it).rootViewNode) }

    private fun node(view: AssistStructure.ViewNode): Node<AutofillId> {
        fun attribute(name: String) = view.htmlInfo?.attributes?.firstOrNull { it.first == name }?.second
        val text = view.autofillId != null && view.autofillType == android.view.View.AUTOFILL_TYPE_TEXT
        return Node(
            id = view.autofillId.takeIf { text },
            info = FieldInfo(
                hints = view.autofillHints?.toList().orEmpty(),
                inputType = view.inputType,
                htmlType = attribute("type"),
                htmlAutocomplete = attribute("autocomplete"),
                idEntry = view.idEntry,
                hint = view.hint,
            ),
            webDomain = view.webDomain,
            webScheme = view.webScheme,
            children = (0 until view.childCount).map { node(view.getChildAt(it)) },
            text = view.autofillValue?.takeIf { text && it.isText }?.textValue?.toString(),
        )
    }

    /** SHA-256 fingerprints of the certificates the package's contents are signed with now. */
    fun certificates(context: Context, packageName: String): List<String> = try {
        context.packageManager
            .getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            .signingInfo
            ?.apkContentsSigners
            ?.map { Fingerprints.sha256(it.toByteArray()) }
            .orEmpty()
    } catch (_: PackageManager.NameNotFoundException) {
        emptyList()
    }
}

/**
 * The fields Android offers to save once a form is submitted: the password
 * is required, the username optional. `null` for a form without a password
 * field, which has nothing worth saving.
 */
data class SaveFields<Id>(val types: Int, val required: Id, val optional: Id?) {
    companion object {
        fun <Id> of(targets: Targets<Id>): SaveFields<Id>? {
            val password = targets.password ?: return null
            val username = targets.username
            val types = SaveInfo.SAVE_DATA_TYPE_PASSWORD or if (username != null) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0
            return SaveFields(types, password, username)
        }
    }
}

/**
 * The [SaveInfo] of `fields`. Many apps and sites submit a login without
 * leaving the screen, so Android offers the save once every field of the
 * form is gone from view, as well as when the activity ends.
 */
fun saveInfo(fields: SaveFields<AutofillId>): SaveInfo = SaveInfo.Builder(fields.types, arrayOf(fields.required)).apply {
    fields.optional?.let { setOptionalIds(arrayOf(it)) }
    setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
}.build()

/**
 * The "Fill with pasejo" entry for the fields of `targets`: one dataset
 * whose values are unknown until [FillActivity] authenticates and answers
 * with the filled dataset. The authentication sits on the dataset, so
 * Android fills the returned dataset at once; on the response it would
 * expect a whole response back and drop a dataset. A form with a password
 * field also declares what Android may offer to save.
 */
fun offer(context: Context, targets: Targets<AutofillId>, sender: IntentSender): FillResponse {
    val label = RemoteViews(context.packageName, android.R.layout.simple_list_item_1).apply {
        setTextViewText(android.R.id.text1, context.getString(R.string.autofill_entry))
    }
    val dataset = Dataset.Builder(Presentations.Builder().setMenuPresentation(label).build()).apply {
        for (id in targets.ids) setField(id, null)
        setAuthentication(sender)
    }.build()
    return FillResponse.Builder().addDataset(dataset).apply {
        SaveFields.of(targets)?.let { setSaveInfo(saveInfo(it)) }
    }.build()
}

/**
 * Offers one entry, "Fill with pasejo", on every login form, and offers
 * to save the login typed into a form with a password field. Choosing the
 * entry opens [FillActivity], which authenticates, lists the matches and
 * fills the chosen credential; a save opens [SaveActivity], where the
 * person picks the store and confirms. The service itself reads and
 * writes no secrets.
 */
class PasejoAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellation: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return callback.onSuccess(null)
        val form = Forms.read(this, structure) ?: return callback.onSuccess(null)
        val intent = Intent(this, FillActivity::class.java)
        val sender = PendingIntent.getActivity(
            this,
            request.id,
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
        ).intentSender
        callback.onSuccess(offer(this, form.targets, sender))
    }

    /**
     * Hands the typed login to [SaveActivity] through the app's memory,
     * so the password never travels in an intent that the system keeps
     * for as long as the pending intent lives.
     */
    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        val read = Forms.readLogin(this, request.fillContexts.map { it.structure })
        val draft = read?.let { (caller, login) ->
            Saves.draft(caller, Browsers.trusted(caller.packageName, caller.certificates), login.username, login.password)
        } ?: return callback.onFailure(getString(R.string.save_nothing))
        val token = (application as PasejoApp).pendingSaves.put(draft)
        val intent = Intent(this, SaveActivity::class.java).putExtra(SaveActivity.EXTRA_TOKEN, token)
        val sender = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
        ).intentSender
        callback.onSuccess(sender)
    }
}
