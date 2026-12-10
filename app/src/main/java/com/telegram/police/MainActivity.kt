package com.telegram.police

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        // The whole UI is measured against a 1920 px desktop screen, then scaled up a little
        // so everything lands a bit bigger than a pure 1920 desktop.
        private const val DESKTOP_WIDTH_PX = 1920f
        private const val UI_SCALE = 1.12f
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        val widthPx = newBase.resources.displayMetrics.widthPixels
        if (widthPx <= 0) {
            super.attachBaseContext(newBase)
            return
        }
        val targetDp = DESKTOP_WIDTH_PX / UI_SCALE
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.densityDpi = (widthPx * 160f / targetDp).toInt().coerceIn(72, 640)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    private var client: Client? = null
    private lateinit var prefs: SharedPreferences
    private var fontRegular: Typeface? = null
    private var fontBold: Typeface? = null

    private lateinit var flipper: ViewFlipper
    private lateinit var bgView: ImageView

    // login page
    private lateinit var loginHint: TextView
    private lateinit var loginInput: EditText
    private var loginMode = ""

    // list page
    private lateinit var profileBtn: TextView
    private val chats = LinkedHashMap<Long, TdApi.Chat>()
    private var chatOrder = mutableListOf<TdApi.Chat>()
    private lateinit var chatAdapter: BaseAdapter
    private var meName = ""
    private var meText = ""
    private val users = HashMap<Long, TdApi.User>()
    private val pendingUsers = HashSet<Long>()

    // chat page
    private lateinit var chatTitle: TextView
    private val messages = mutableListOf<TdApi.Message>()
    private lateinit var msgAdapter: BaseAdapter
    private var currentChatId: Long = 0

    // reply state
    private lateinit var replyBar: View
    private lateinit var replyBarText: TextView
    private var replyTarget: TdApi.Message? = null
    private var replyPinned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("telegram-police", MODE_PRIVATE)
        try { fontRegular = Typeface.createFromAsset(assets, "fonts/Inter.ttf") } catch (_: Exception) {}
        fontBold = fontRegular

        setContentView(R.layout.activity_main)
        flipper = findViewById(R.id.flipper)
        bgView = findViewById(R.id.bgView)
        loginHint = findViewById(R.id.loginHint)
        loginInput = findViewById(R.id.loginInput)
        profileBtn = findViewById(R.id.profileBtn)
        chatTitle = findViewById(R.id.chatTitle)

        applyFont(findViewById(android.R.id.content))
        applyBackground(prefs.getString("bg", null))

        // adapters
        chatAdapter = object : BaseAdapter() {
            override fun getCount() = chatOrder.size
            override fun getItem(i: Int) = chatOrder[i]
            override fun getItemId(i: Int) = chatOrder[i].id
            override fun getView(i: Int, v: View?, parent: ViewGroup): View {
                val row = v ?: layoutInflater.inflate(R.layout.item_chat, parent, false)
                val c = chatOrder[i]
                row.findViewById<TextView>(R.id.chatName).text = c.title
                row.findViewById<TextView>(R.id.chatPreview).text = previewOf(c)
                applyFont(row)
                return row
            }
        }
        findViewById<ListView>(R.id.chatList).adapter = chatAdapter
        findViewById<ListView>(R.id.chatList).setOnItemClickListener { _, _, i, _ -> openChat(chatOrder[i].id) }

        msgAdapter = object : BaseAdapter() {
            override fun getCount() = messages.size
            override fun getItem(i: Int) = messages[i]
            override fun getItemId(i: Int) = messages[i].id
            override fun getView(i: Int, v: View?, parent: ViewGroup): View {
                val row = v ?: layoutInflater.inflate(R.layout.item_message, parent, false)
                val m = messages[i]
                val bubble = row.findViewById<LinearLayout>(R.id.bubble)
                val tv = row.findViewById<TextView>(R.id.msgText)
                val quoteTv = row.findViewById<TextView>(R.id.quoteText)
                tv.text = textOf(m)
                val rp = m.replyTo
                if (rp != null && rp.constructor == TdApi.MessageReplyToMessage.CONSTRUCTOR) {
                    val r = rp as TdApi.MessageReplyToMessage
                    quoteTv.visibility = View.VISIBLE
                    quoteTv.text = "\u258E " + textOfContent(r.content).take(60)
                } else {
                    quoteTv.visibility = View.GONE
                }
                val nameTv = row.findViewById<TextView>(R.id.senderName)
                val label = if (!m.isOutgoing && isGroup(currentChatId)) senderLabel(m) else ""
                if (label.isNotEmpty()) {
                    nameTv.text = label
                    nameTv.visibility = View.VISIBLE
                } else {
                    nameTv.visibility = View.GONE
                }
                if (m.isOutgoing) {
                    bubble.setBackgroundResource(R.drawable.bubble_out)
                    (row as LinearLayout).gravity = Gravity.END
                } else {
                    bubble.setBackgroundResource(R.drawable.bubble_in)
                    (row as LinearLayout).gravity = Gravity.START
                }
                attachSwipe(row, m)
                applyFont(row)
                return row
            }
        }
        findViewById<ListView>(R.id.msgList).adapter = msgAdapter

        replyBar = findViewById(R.id.replyBar)
        replyBarText = findViewById(R.id.replyBarText)
        findViewById<TextView>(R.id.replyBarClose).setOnClickListener { clearReply() }

        // buttons
        findViewById<TextView>(R.id.backBtn).setOnClickListener { showListPage() }
        findViewById<TextView>(R.id.bgBtnList).setOnClickListener { pickBackground() }
        findViewById<TextView>(R.id.bgBtnChat).setOnClickListener { pickBackground() }
        findViewById<TextView>(R.id.logoutBtn).setOnClickListener { confirmLogout() }
        profileBtn.setOnClickListener {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog)
                .setTitle("My profile")
                .setMessage(if (meText.isEmpty()) "Loading..." else meText)
                .setPositiveButton("OK", null)
                .show()
        }
        findViewById<Button>(R.id.loginGo).setOnClickListener { submitLogin() }
        loginInput.setOnEditorActionListener { _, _, _ -> submitLogin(); true }

        findViewById<TextView>(R.id.sendBtn).setOnClickListener { submitMessage() }
        findViewById<EditText>(R.id.msgInput).setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { submitMessage(); true } else false
        }
        // Hardware keyboard: Enter sends, Shift/Alt+Enter inserts a newline
        findViewById<EditText>(R.id.msgInput).setOnKeyListener { v, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.isShiftPressed || event.isAltPressed) {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                        val et = v as EditText
                        et.text.insert(et.selectionStart.coerceAtLeast(0), "\n")
                    }
                    true
                } else {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) submitMessage()
                    true
                }
            } else false
        }

        if (prefs.contains("api_id")) startClient() else askApiCredentials()
    }

    // ---------- setup ----------

    private fun askApiCredentials() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val idIn = EditText(this).apply {
            hint = "API ID (my.telegram.org)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val hashIn = EditText(this).apply { hint = "API hash" }
        layout.addView(idIn); layout.addView(hashIn)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog)
            .setTitle("Telegram Police")
            .setMessage("One-time setup")
            .setView(layout)
            .setCancelable(false)
            .setPositiveButton("Save") { _, _ ->
                val id = idIn.text.toString().toIntOrNull()
                val hash = hashIn.text.toString().trim()
                if (id == null || hash.isEmpty()) {
                    Toast.makeText(this, "API ID and hash are required", Toast.LENGTH_LONG).show()
                    askApiCredentials()
                } else {
                    prefs.edit().putInt("api_id", id).putString("api_hash", hash).apply()
                    startClient()
                }
            }
            .show()
    }

    private fun startClient() {
        client = Client.create({ obj -> runOnUiThread { onUpdate(obj) } }, null, null)
    }

    private fun send(f: TdApi.Function<*>, handler: Client.ResultHandler? = null) {
        client?.send(f, handler ?: Client.ResultHandler { obj -> runOnUiThread { onUpdate(obj) } }, null)
    }

    // ---------- updates ----------

    private fun onUpdate(obj: TdApi.Object) {
        when (obj.constructor) {
            TdApi.UpdateAuthorizationState.CONSTRUCTOR ->
                onAuth((obj as TdApi.UpdateAuthorizationState).authorizationState)

            TdApi.UpdateNewChat.CONSTRUCTOR -> {
                val c = (obj as TdApi.UpdateNewChat).chat
                chats[c.id] = c; rebuildChats()
            }
            TdApi.UpdateChatLastMessage.CONSTRUCTOR -> {
                val u = obj as TdApi.UpdateChatLastMessage
                chats[u.chatId]?.let { it.lastMessage = u.lastMessage; it.positions = u.positions; rebuildChats() }
            }
            TdApi.UpdateChatPosition.CONSTRUCTOR -> {
                val u = obj as TdApi.UpdateChatPosition
                chats[u.chatId]?.let { c ->
                    c.positions = c.positions.map { if (it.list.constructor == u.position.list.constructor) u.position else it }.toTypedArray()
                    if (c.positions.none { it.list.constructor == u.position.list.constructor }) c.positions += u.position
                    rebuildChats()
                }
            }
            TdApi.UpdateChatTitle.CONSTRUCTOR -> {
                val u = obj as TdApi.UpdateChatTitle
                chats[u.chatId]?.let { it.title = u.title; rebuildChats() }
                if (u.chatId == currentChatId) chatTitle.text = u.title
            }
            TdApi.User.CONSTRUCTOR -> {
                val u = obj as TdApi.User
                users[u.id] = u
                pendingUsers.remove(u.id)
                msgAdapter.notifyDataSetChanged()
            }
            TdApi.UpdateUser.CONSTRUCTOR -> {
                val u = (obj as TdApi.UpdateUser).user
                users[u.id] = u
                msgAdapter.notifyDataSetChanged()
            }
            TdApi.UpdateNewMessage.CONSTRUCTOR -> {
                val m = (obj as TdApi.UpdateNewMessage).message
                requestSender(m)
                if (m.chatId == currentChatId) {
                    messages.add(m)
                    msgAdapter.notifyDataSetChanged()
                }
            }
            TdApi.Chats.CONSTRUCTOR -> {
                for (id in (obj as TdApi.Chats).chatIds) send(TdApi.GetChat(id))
            }
            TdApi.Chat.CONSTRUCTOR -> {
                val c = obj as TdApi.Chat
                chats[c.id] = c; rebuildChats()
            }
            TdApi.Messages.CONSTRUCTOR -> {
                val ms = (obj as TdApi.Messages).messages
                messages.clear()
                messages.addAll(ms.reversed())
                for (m in messages) requestSender(m)
                msgAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun onAuth(state: TdApi.AuthorizationState) {
        when (state.constructor) {
            TdApi.AuthorizationStateWaitTdlibParameters.CONSTRUCTOR -> {
                val p = TdApi.SetTdlibParameters()
                p.databaseDirectory = File(filesDir, "td").absolutePath
                p.useFileDatabase = false
                p.useChatInfoDatabase = true
                p.useMessageDatabase = true
                p.useSecretChats = true
                p.apiId = prefs.getInt("api_id", 0)
                p.apiHash = prefs.getString("api_hash", "")
                p.systemLanguageCode = Locale.getDefault().language
                p.deviceModel = "Android"
                p.systemVersion = Build.VERSION.RELEASE
                p.applicationVersion = "1.0"
                send(p)
            }
            TdApi.AuthorizationStateWaitPhoneNumber.CONSTRUCTOR ->
                showLoginPage("Phone number (+20...)", "phone", InputType.TYPE_CLASS_PHONE)
            TdApi.AuthorizationStateWaitCode.CONSTRUCTOR ->
                showLoginPage("Enter the code Telegram sent you", "code", InputType.TYPE_CLASS_NUMBER)
            TdApi.AuthorizationStateWaitPassword.CONSTRUCTOR ->
                showLoginPage("Enter your 2-step password", "pass",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            TdApi.AuthorizationStateReady.CONSTRUCTOR -> {
                showListPage()
                send(TdApi.GetMe()) { obj -> runOnUiThread { onMe(obj) } }
                send(TdApi.GetChats(TdApi.ChatListMain(), 100))
            }
        }
    }

    private fun onMe(obj: TdApi.Object) {
        if (obj.constructor != TdApi.User.CONSTRUCTOR) return
        val u = obj as TdApi.User
        val name = (u.firstName + " " + u.lastName).trim()
        val unames = u.usernames
        val un = if (unames != null && unames.activeUsernames.isNotEmpty())
            "@" + unames.activeUsernames[0] else ""
        meName = name
        meText = "$name\n$un\n+${u.phoneNumber}"
        profileBtn.text = name
    }

    // ---------- login ----------

    private fun showLoginPage(hint: String, mode: String, inputType: Int) {
        flipper.displayedChild = 0
        loginHint.text = hint
        loginMode = mode
        loginInput.setText("")
        loginInput.inputType = inputType
    }

    private fun submitLogin() {
        val v = loginInput.text.toString().trim()
        if (v.isEmpty()) return
        when (loginMode) {
            "phone" -> send(TdApi.SetAuthenticationPhoneNumber(v, null))
            "code" -> send(TdApi.CheckAuthenticationCode(v))
            "pass" -> send(TdApi.CheckAuthenticationPassword(v))
        }
        loginInput.setText("")
        loginHint.text = "Checking..."
    }

    // ---------- chat list ----------

    private fun showListPage() {
        flipper.displayedChild = 1
        currentChatId = 0
        send(TdApi.GetChats(TdApi.ChatListMain(), 100))
    }

    private fun orderOf(c: TdApi.Chat): Long {
        for (p in c.positions) if (p.list.constructor == TdApi.ChatListMain.CONSTRUCTOR) return p.order
        return 0L
    }

    private fun rebuildChats() {
        val withPos = chats.values.filter { orderOf(it) > 0L }.sortedByDescending { orderOf(it) }
        chatOrder = if (withPos.isNotEmpty()) withPos.toMutableList()
                    else chats.values.sortedByDescending { it.id }.toMutableList()
        chatAdapter.notifyDataSetChanged()
    }

    private fun previewOf(c: TdApi.Chat): String {
        val m = c.lastMessage ?: return ""
        return textOf(m)
    }

    // ---------- chat view ----------

    private fun openChat(id: Long) {
        currentChatId = id
        val c = chats[id] ?: return
        chatTitle.text = c.title
        clearReply()
        messages.clear()
        msgAdapter.notifyDataSetChanged()
        flipper.displayedChild = 2
        send(TdApi.OpenChat(id))
        send(TdApi.GetChatHistory(id, 0, 0, 50, false))
    }

    // ---------- reply ----------

    private fun attachSwipe(row: View, m: TdApi.Message) {
        var downX = 0f
        var downY = 0f
        var swiping = false
        var longPressFired = false
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val lpRunnable = Runnable {
            if (!swiping) { longPressFired = true; showMessageMenu(m) }
        }
        row.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; swiping = false; longPressFired = false
                    handler.postDelayed(lpRunnable, 500)
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!swiping && kotlin.math.abs(dx) > 60 && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 2) {
                        swiping = true
                        handler.removeCallbacks(lpRunnable)
                        (v.parent as? android.view.ViewGroup)?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (!swiping && kotlin.math.abs(dy) > 40) handler.removeCallbacks(lpRunnable)
                    if (swiping) v.translationX = dx.coerceIn(-240f, 240f)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(lpRunnable)
                    if (swiping) {
                        val dx = ev.rawX - downX
                        v.animate().translationX(0f).setDuration(150).start()
                        if (kotlin.math.abs(dx) > 200) setReplyTo(m, pinned = false)
                    }
                    swiping = false
                }
            }
            true
        }
    }

    private fun showMessageMenu(m: TdApi.Message) {
        val items = if (replyPinned && replyTarget?.id == m.id)
            arrayOf("Reply", "Unpin reply")
        else
            arrayOf("Reply", "Pin reply")
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> setReplyTo(m, pinned = false)
                    1 -> if (replyPinned && replyTarget?.id == m.id) clearReply() else setReplyTo(m, pinned = true)
                }
            }
            .show()
    }

    private fun setReplyTo(m: TdApi.Message, pinned: Boolean) {
        replyTarget = m
        replyPinned = pinned
        replyBar.visibility = View.VISIBLE
        replyBarText.text = (if (pinned) "Pinned reply: " else "Replying to: ") + textOf(m).take(50)
        applyFont(replyBar)
    }

    private fun clearReply() {
        replyTarget = null
        replyPinned = false
        replyBar.visibility = View.GONE
    }

    private fun textOf(m: TdApi.Message): String = textOfContent(m.content)

    private fun textOfContent(c: TdApi.MessageContent?): String {
        if (c == null) return ""
        return when (c.constructor) {
            TdApi.MessageText.CONSTRUCTOR -> (c as TdApi.MessageText).text.text
            TdApi.MessagePhoto.CONSTRUCTOR -> "[photo] " + ((c as TdApi.MessagePhoto).caption?.text ?: "")
            TdApi.MessageVideo.CONSTRUCTOR -> "[video] " + ((c as TdApi.MessageVideo).caption?.text ?: "")
            TdApi.MessageDocument.CONSTRUCTOR -> "[file] " + ((c as TdApi.MessageDocument).caption?.text ?: "")
            TdApi.MessageVoiceNote.CONSTRUCTOR -> "[voice]"
            TdApi.MessageSticker.CONSTRUCTOR -> "[sticker] " + ((c as TdApi.MessageSticker).sticker?.emoji ?: "")
            TdApi.MessageAnimatedEmoji.CONSTRUCTOR -> (c as TdApi.MessageAnimatedEmoji).emoji ?: "[emoji]"
            else -> "[media]"
        }.trim()
    }

    private fun submitMessage() {
        val input = findViewById<EditText>(R.id.msgInput)
        val v = input.text.toString().trim()
        if (v.isEmpty() || currentChatId == 0L) return
        input.setText("")
        val rt = replyTarget
        val replyTo = rt?.let { TdApi.InputMessageReplyToMessage(it.id, null, 0, null) }
        send(TdApi.SendMessage(currentChatId, null, replyTo, null, null,
            TdApi.InputMessageText(TdApi.FormattedText(v, null), null, true)))
        if (!replyPinned) clearReply()
    }

    // ---------- sender names ----------

    private fun isGroup(chatId: Long): Boolean {
        val t = chats[chatId]?.type ?: return false
        return t.constructor == TdApi.ChatTypeBasicGroup.CONSTRUCTOR ||
               t.constructor == TdApi.ChatTypeSupergroup.CONSTRUCTOR
    }

    private fun requestSender(m: TdApi.Message) {
        val s = m.senderId
        if (s == null || s.constructor != TdApi.MessageSenderUser.CONSTRUCTOR) return
        val uid = (s as TdApi.MessageSenderUser).userId
        if (!users.containsKey(uid) && !pendingUsers.contains(uid)) {
            pendingUsers.add(uid)
            send(TdApi.GetUser(uid))
        }
    }

    private fun senderLabel(m: TdApi.Message): String {
        val s = m.senderId ?: return ""
        when (s.constructor) {
            TdApi.MessageSenderUser.CONSTRUCTOR -> {
                val uid = (s as TdApi.MessageSenderUser).userId
                val u = users[uid]
                if (u == null) { requestSender(m); return "" }
                val name = (u.firstName + " " + u.lastName).trim()
                if (name.isNotEmpty()) return name
                val un = u.usernames?.activeUsernames?.firstOrNull()
                if (!un.isNullOrEmpty()) return "@" + un
                if (u.phoneNumber.isNotEmpty()) return "+" + u.phoneNumber
                return "User $uid"
            }
            TdApi.MessageSenderChat.CONSTRUCTOR -> {
                val cid = (s as TdApi.MessageSenderChat).chatId
                return chats[cid]?.title ?: ""
            }
        }
        return ""
    }

    // ---------- logout ----------

    private fun confirmLogout() {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog)
            .setTitle("Log out")
            .setMessage("Log out of this account and sign in with another number?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Log out") { _, _ -> doLogout() }
            .show()
    }

    private fun doLogout() {
        send(TdApi.LogOut())
        chats.clear()
        chatOrder = mutableListOf()
        chatAdapter.notifyDataSetChanged()
        messages.clear()
        msgAdapter.notifyDataSetChanged()
        users.clear()
        pendingUsers.clear()
        currentChatId = 0
        meName = ""
        meText = ""
        profileBtn.text = "Telegram Police"
        clearReply()
        showLoginPage("Logging out...", "", InputType.TYPE_CLASS_TEXT)
    }

    // ---------- background ----------

    private fun pickBackground() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(i, 42)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && resultCode == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            prefs.edit().putString("bg", uri.toString()).apply()
            applyBackground(uri.toString())
        }
    }

    private fun applyBackground(uriStr: String?) {
        if (uriStr.isNullOrEmpty()) { bgView.setImageDrawable(null); return }
        try { bgView.setImageURI(Uri.parse(uriStr)) } catch (_: Exception) {}
    }

    // ---------- misc ----------

    private fun applyFont(v: View) {
        if (v is TextView && fontRegular != null) {
            v.typeface = if (v.typeface != null && v.typeface.isBold) fontBold else fontRegular
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) applyFont(v.getChildAt(i))
    }

    override fun onDestroy() {
        super.onDestroy()
        client?.send(TdApi.Close(), null, null)
    }
}
