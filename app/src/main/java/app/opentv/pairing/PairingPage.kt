/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.pairing

/**
 * The page the phone sees.
 *
 * Deliberately one self-contained document with no external requests of any kind — no fonts,
 * no frameworks, no analytics. The phone is talking to a television on the local network,
 * which may have no route to the internet at all, and a page that needs a CDN to render would
 * simply fail.
 */
object PairingPage {

    /**
     * @param sent what was filled in when it came back with an [error]. Nobody should have to type
     *   an address and a password twice because of one wrong digit in the code.
     */
    fun form(error: String? = null, sent: Map<String, String> = emptyMap()): String = page(
        """
        <h1>Set up OpenTV</h1>
        <p class="sub">Filling this in here beats using the remote.</p>

        ${if (error != null) "<div class=\"error\">${escape(error)}</div>" else ""}

        <form method="post" action="/submit" autocomplete="off">
          <div class="seg">${kinds(sent["kind"])}</div>
          <p class="hint">For Plex, choose “Plex, Jellyfin or a TV tuner” on the TV instead.</p>

          <label for="name">Name <span class="opt">optional</span></label>
          <input id="name" name="name" type="text" placeholder="Living room provider"${value(sent["name"])}>

          <label for="url" id="url-label">Server address</label>
          <input id="url" name="url" type="text" inputmode="url" required
                 placeholder="http://example.com:8080"${value(sent["url"])}
                 autocapitalize="off" autocorrect="off" spellcheck="false">
          <p class="hint" id="url-hint">
            Paste the whole line from your provider if that's easier — extra bits get trimmed.
            Several servers for the same login? Enter them all, with a space or a comma between them.
          </p>

          <div id="creds">
            <label for="username">Username</label>
            <input id="username" name="username" type="text"${value(sent["username"])}
                   autocapitalize="off" autocorrect="off" spellcheck="false">

            <label for="password">Password</label>
            <input id="password" name="password" type="password"${value(sent["password"])}>
          </div>

          <div id="guide">
            <label for="epg">Guide (XMLTV) URL <span class="opt">optional</span></label>
            <input id="epg" name="epg" type="url" inputmode="url"${value(sent["epg"])}
                   autocapitalize="off" autocorrect="off" spellcheck="false">
            <p class="hint">Leave blank to use your provider's guide automatically.</p>
          </div>

          <hr>

          <label for="code">Code shown on the TV</label>
          <input id="code" name="code" type="text" inputmode="numeric" pattern="[0-9]*"
                 maxlength="6" required class="code" placeholder="000000"
                 autocomplete="one-time-code">
          <p class="hint">This is what proves it's you standing in front of the telly.</p>

          <button type="submit">Send to TV</button>
        </form>

        <p class="privacy">
          This page is served by your television, over your own network. What you type goes
          straight to it and nowhere else — there is no OpenTV account and no OpenTV server.
        </p>

        <script>
          function toggle() {
            var kind = document.querySelector('input[name=kind]:checked').value;
            var isM3u = kind === 'm3u', isTuner = kind === 'hdhomerun';
            var isServer = kind === 'jellyfin' || kind === 'emby';
            var login = !isM3u && !isTuner;
            document.getElementById('creds').style.display = login ? 'block' : 'none';
            document.getElementById('guide').style.display = isTuner || isServer ? 'none' : 'block';
            document.getElementById('url-label').textContent =
              isM3u ? 'Playlist URL' : (isTuner ? 'Tuner address' : 'Server address');
            document.getElementById('url').placeholder =
              isServer ? '192.168.1.5:8096' : (isTuner ? '192.168.1.20' : 'http://example.com:8080');
            document.getElementById('url-hint').textContent = isM3u
              ? 'The full http link to your .m3u or .m3u8 file.'
              : isServer ? 'The address you open it at in a browser.'
              : isTuner ? "The tuner's address on your own network."
              : "Paste the whole line from your provider if that's easier. " +
                "Several servers for the same login? Enter them all, with a space or a comma between them.";
            document.getElementById('username').required = login;
            document.getElementById('password').required = kind === 'xtream';
          }
          toggle();
          ${onOneLine("document.getElementById('url')")}
        </script>
        """.trimIndent(),
    )

    /**
     * The script that keeps several lines apart when they are pasted into the box [field]. It has only one, and the
     * browser would put them together without anything in between: the end of one server and the beginning of the next.
     */
    internal fun onOneLine(field: String): String = """
          $field.addEventListener('paste', function(e){
            var text = ((e.clipboardData && e.clipboardData.getData('text')) || '').trim();
            if (!/[\r\n]/.test(text)) return;
            e.preventDefault();
            this.setRangeText(text.replace(/\s*[\r\n]+\s*/g, ' '), this.selectionStart, this.selectionEnd, 'end');
          });
    """.trim()

    private fun kinds(chosen: String?): String {
        val known = KINDS.any { (kind, _) -> kind == chosen }
        return KINDS.joinToString("") { (kind, label) ->
            val checked = if (kind == (if (known) chosen else KINDS.first().first)) " checked" else ""
            """<label class="segbtn"><input type="radio" name="kind" value="$kind"$checked onchange="toggle()"><span>$label</span></label>"""
        }
    }

    private fun value(text: String?): String =
        if (text.isNullOrEmpty()) "" else " value=\"${escape(text)}\""

    private val KINDS = listOf(
        "xtream" to "Xtream login",
        "m3u" to "M3U playlist",
        "jellyfin" to "Jellyfin",
        "emby" to "Emby",
        "hdhomerun" to "HDHomeRun",
    )

    fun message(title: String, body: String): String = page(
        """
        <h1>${escape(title)}</h1>
        <p class="sub">${escape(body)}</p>
        """.trimIndent(),
    )

    private fun page(content: String): String = """
        <!DOCTYPE html>
        <html lang="en">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
        <meta name="robots" content="noindex, nofollow">
        <title>Set up OpenTV</title>
        <style>
          :root { --bg:#07080c; --surface:#12141d; --line:#2a2f3d; --text:#e8eaf0;
                  --muted:#a8aec0; --accent:#7c93ff; --err:#ff6b6b; }
          * { box-sizing:border-box; -webkit-tap-highlight-color:transparent; }
          body { margin:0; background:var(--bg); color:var(--text); padding:28px 20px 64px;
                 font:16px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; }
          .wrap { max-width:460px; margin:0 auto; }
          h1 { font-size:1.7rem; margin:0 0 6px; letter-spacing:-.02em; }
          .sub { color:var(--muted); margin:0 0 24px; }
          label { display:block; font-size:.9rem; font-weight:600; margin:18px 0 6px; }
          .opt { font-weight:400; color:var(--muted); font-size:.82rem; }
          input[type=text], input[type=url], input[type=password] {
            width:100%; padding:14px; font-size:17px; /* 16px+ stops iOS zooming on focus */
            background:var(--surface); color:var(--text);
            border:1px solid var(--line); border-radius:10px; }
          input:focus { outline:none; border-color:var(--accent); }
          .code { font-size:26px; letter-spacing:.34em; text-align:center; font-weight:600; }
          .hint { color:var(--muted); font-size:.85rem; margin:6px 0 0; }
          .seg { display:flex; flex-wrap:wrap; gap:8px; margin-bottom:6px; }
          .segbtn { flex:1 1 40%; margin:0; }
          .segbtn input { position:absolute; opacity:0; pointer-events:none; }
          .segbtn span { display:block; text-align:center; padding:12px;
            background:var(--surface); border:1px solid var(--line); border-radius:10px;
            font-weight:500; font-size:.95rem; }
          .segbtn input:checked + span { background:#3a447a; border-color:var(--accent); }
          button { width:100%; margin-top:26px; padding:17px; font-size:17px; font-weight:600;
            background:var(--accent); color:#0a0c14; border:0; border-radius:11px; }
          button:active { opacity:.85; }
          hr { border:0; border-top:1px solid var(--line); margin:28px 0 4px; }
          .error { background:#2a1416; border:1px solid var(--err); color:#ffc9c9;
            padding:12px 14px; border-radius:10px; margin-bottom:18px; font-size:.92rem; }
          .privacy { color:var(--muted); font-size:.82rem; margin-top:30px; }
        </style>
        </head>
        <body><div class="wrap">
        $content
        </div></body>
        </html>
    """.trimIndent()

    /** Minimal HTML escaping. Everything interpolated into the page goes through here. */
    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
