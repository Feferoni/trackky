package adminweb

// pageHTML is the one template of the page; .Page picks the body. Everything is escaped by
// html/template; the only inline code is the stylesheet and the countdown, both with the
// per-response CSP nonce.
const pageHTML = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<link rel="icon" type="image/svg+xml" href="{{.Base}}/icon.svg">
<link rel="icon" type="image/png" sizes="32x32" href="{{.Base}}/icon-32.png">
<link rel="apple-touch-icon" href="{{.Base}}/apple-touch-icon.png">
<link rel="manifest" href="{{.Base}}/manifest.webmanifest">
{{if .Waiting}}<meta http-equiv="refresh" content="2">{{end}}
<title>{{.Title}} · trackky admin</title>
<style nonce="{{.Nonce}}">
body{font:16px/1.5 system-ui,sans-serif;max-width:46rem;margin:1rem auto;padding:0 1rem;color:#1b1b1b;background:#fafafa}
h1{font-size:1.4rem}h2{font-size:1.1rem;margin-top:1.6rem}
nav{display:flex;gap:1rem;align-items:center;margin-bottom:1rem}nav form{margin-left:auto}
.box{background:#fff;border:1px solid #ccc;border-radius:6px;padding:.8rem 1rem;margin:.8rem 0}
.err{border-color:#b00020;color:#b00020}.warn{border-color:#9a6700;background:#fff8e1}.okb{border-color:#1a7f37}
label{display:block;margin:.6rem 0 .2rem}input[type=text],input[type=password],input[type=number],select{width:100%;padding:.4rem;box-sizing:border-box}
button{padding:.45rem .9rem;margin:.4rem .4rem .4rem 0;cursor:pointer}
code{word-break:break-all;background:#eee;padding:.1rem .3rem}table{border-collapse:collapse;width:100%}td,th{border-bottom:1px solid #ddd;padding:.25rem .4rem;text-align:left}
.qr{text-align:center}
</style></head><body>
<h1>trackky admin</h1>
{{if and .CSRF (ne .Page "login")}}<nav><a href="{{.Base}}/">Dashboard</a><a href="{{.Base}}/qr">Phone setup</a><a href="{{.Base}}/certificate">Certificate</a>
<form method="post" action="{{.Base}}/logout"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Sign out</button></form></nav>{{end}}
{{if .Error}}<div class="box err" role="alert">{{.Error}}</div>{{end}}
{{if .Notice}}<div class="box okb">{{.Notice}}</div>{{end}}

{{if eq .Page "login"}}
{{if .NoHash}}<div class="box warn">No admin password is set, so nobody can sign in. On the Pi, run
<code>cd ~/git/trackky/deploy &amp;&amp; read -rs P &amp;&amp; printf '%s\n' "$P" | ./trk pi agent admin-password --dir . ; unset P</code>
and reload this page.</div>
{{else}}
<form method="post" action="{{.Base}}/login">
<input type="hidden" name="csrf" value="{{.LoginToken}}">
<label for="username">User</label>
<input id="username" name="username" type="text" autocomplete="username" value="admin" readonly>
<label for="password">Admin password</label>
<input id="password" name="password" type="password" autocomplete="current-password" required maxlength="1024" autofocus>
<button type="submit">Sign in</button></form>{{end}}
<p><a href="{{.Base}}/certificate">Install the trackky certificate</a> (so this browser trusts the page and can save the password)</p>

{{else if eq .Page "dashboard"}}
<div class="box"><h2>Phone setup</h2><p>The QR code and link the phone scans.</p><p><a href="{{.Base}}/qr">Show the QR code</a></p>
<form method="post" action="{{.Base}}/do/publish_setup_link"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Refresh setup link</button></form></div>
<div class="box"><h2>Certificate</h2><p>Trust trackky's certificate on a PC or phone, so browsers stop warning.</p><p><a href="{{.Base}}/certificate">Show the certificate page</a></p></div>
<div class="box"><h2>Status</h2>
<form method="post" action="{{.Base}}/do/status"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Check status</button></form></div>
<div class="box"><h2>Keys and passwords</h2>
<p><a href="{{.Base}}/form/regen_token">Regenerate the API token</a> (the phone must scan the QR code again)</p>
<p><a href="{{.Base}}/form/set_grafana_password">Set the Grafana password</a></p>
<p><a href="{{.Base}}/form/set_admin_password">Set the admin page password</a></p></div>
<div class="box"><h2>Ports and hosts</h2>
<p><a href="{{.Base}}/form/set_ports">Change ports, bind address or host names</a>. The change is undone after 2 minutes unless you keep it.</p>
<p>After a change, open the new address and press Keep:</p>
<form method="post" action="{{.Base}}/do/confirm"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Keep the pending change</button></form></div>
<div class="box"><h2>Restart</h2><p><a href="{{.Base}}/form/restart">Restart the stack or one service</a></p></div>

{{else if eq .Page "qr"}}
{{if .LinkErr}}<div class="box warn">{{.LinkErr}} Press "Refresh setup link" on the dashboard.</div>{{else}}
<div class="box warn">After the API token is regenerated, the phone must scan this code again. Anyone who sees this page can read the token: do not share a screenshot.</div>
<div class="qr">{{.QR}}</div>
<table><tr><th>Host</th><td>{{.Link.Host}}</td></tr>
{{if .Link.Remote}}<tr><th>Remote host</th><td>{{.Link.Remote}}</td></tr>{{end}}
<tr><th>HTTPS port</th><td>{{.Link.Port}}</td></tr>
<tr><th>CA fingerprint (SHA-256)</th><td><code>{{.Link.CA}}</code></td></tr>
<tr><th>Generated</th><td>{{.Link.GeneratedAt}}</td></tr></table>
<p>Setup link (contains the token): <code>{{.Link.Link}}</code></p>{{end}}

{{else if eq .Page "certificate"}}
<h2>Trust the trackky certificate</h2>
<p>trackky signs its own certificate (Caddy's internal CA). Install this one certificate once on each device, and browsers open this page and Grafana without a warning and offer to save passwords. The trackky app does not need it: it pins the certificate after the setup QR code.</p>
{{with .Cert}}
<div class="box"><p><a href="/trackky-ca.crt">Download the certificate</a> (<code>/trackky-ca.crt</code>)</p>
{{if .Fingerprint}}<p>SHA-256 fingerprint, compare it with what the device shows:<br><code>{{.Fingerprint}}</code></p>
{{else}}<p>The fingerprint is not known yet: the helper has not published it. Sign in and press "Refresh setup link", or run <code>mise run pi:ca</code>.</p>{{end}}</div>
{{if $.QR}}<div class="qr">{{$.QR}}<p>Scan with the phone camera to download the certificate:<br><code>{{.URL}}</code></p></div>{{end}}
{{range .Sections}}<div class="box"><h2 id="{{.ID}}">{{.Title}}</h2><ol>{{range .Steps}}<li>{{.}}</li>{{end}}</ol>
{{if .Command}}<p><code>{{.Command}}</code></p>{{end}}</div>{{end}}
{{end}}
<p>This certificate is public; the page shows no secret. <a href="{{.Base}}/">Back to the dashboard</a></p>

{{else if eq .Page "form"}}
{{if eq .Action "regen_token"}}
<h2>Regenerate the API token</h2>
<div class="box warn">The old token stops working at once. The phone cannot sync until you scan the new QR code. The new token is shown once.</div>
<form method="post" action="{{.Base}}/do/regen_token"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label><input type="checkbox" name="confirm" value="yes"> Yes, replace the API token</label><button type="submit">Regenerate</button></form>
{{else if eq .Action "set_grafana_password"}}
<h2>Set the Grafana password</h2>
<form method="post" action="{{.Base}}/do/set_grafana_password" autocomplete="off"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label for="p1">New password (16 to 128 visible characters, no spaces, none of $ " ' \ # backtick)</label>
<input id="p1" name="password" type="password" autocomplete="new-password" required minlength="16" maxlength="128">
<label for="p2">Repeat</label><input id="p2" name="password2" type="password" autocomplete="new-password" required maxlength="128">
<label><input type="checkbox" name="confirm" value="yes"> Yes, change the Grafana password</label><button type="submit">Change</button></form>
{{else if eq .Action "set_admin_password"}}
<h2>Set the admin page password</h2>
<div class="box warn">The page restarts and you sign in again with the new password.</div>
<form method="post" action="{{.Base}}/do/set_admin_password"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label for="username">User</label>
<input id="username" name="username" type="text" autocomplete="username" value="admin" readonly>
<label for="cur">Current password</label><input id="cur" name="current" type="password" autocomplete="current-password" required maxlength="1024">
<label for="p1">New password (16 to 128 visible characters, no spaces, none of $ " ' \ # backtick)</label>
<input id="p1" name="password" type="password" autocomplete="new-password" required minlength="16" maxlength="128">
<label for="p2">Repeat</label><input id="p2" name="password2" type="password" autocomplete="new-password" required maxlength="128">
<label><input type="checkbox" name="confirm" value="yes"> Yes, change the admin password</label><button type="submit">Change</button></form>
{{else if eq .Action "set_ports"}}
<h2>Ports and hosts</h2>
<div class="box warn">Leave a field empty to keep it. The stack restarts, then the old values come back after 2 minutes unless you open the new address and press Keep.</div>
<form method="post" action="{{.Base}}/do/set_ports"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label for="hp">HTTPS port</label><input id="hp" name="https_port" type="number" min="1" max="65535" value="{{index .Form "https_port"}}">
<label for="hh">HTTP port (redirects to HTTPS)</label><input id="hh" name="http_port" type="number" min="1" max="65535" value="{{index .Form "http_port"}}">
<label for="ba">Bind address (an IP, e.g. 0.0.0.0)</label><input id="ba" name="bind_addr" type="text" value="{{index .Form "bind_addr"}}">
<label for="ho">Host (LAN IP or name the phone uses)</label><input id="ho" name="host" type="text" value="{{index .Form "host"}}">
<label for="rh">Remote host (Tailscale IP or name)</label><input id="rh" name="remote_host" type="text" value="{{index .Form "remote_host"}}">
<label><input type="checkbox" name="clear_remote" value="yes"> Remove the remote host</label>
<label><input type="checkbox" name="confirm" value="yes"> Yes, apply this change (undone after 2 minutes unless kept)</label>
<button type="submit">Apply</button></form>
{{else if eq .Action "restart"}}
<h2>Restart</h2>
<form method="post" action="{{.Base}}/do/restart"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label for="svc">What</label><select id="svc" name="service"><option value="">The whole stack</option>
{{range .Services}}<option value="{{.}}">{{.}}</option>{{end}}</select>
<button type="submit">Restart</button></form>
{{end}}

{{else if eq .Page "result"}}
<h2>Result</h2>
{{if .Waiting}}<div class="box">Waiting for the helper... (this page reloads by itself)</div>
{{else if .Stale}}<div class="box warn">No answer from the helper. Is it running? On the Pi: <code>systemctl --user status trackky-admin-agent</code>. After a restart or a port change this page may have been restarted too: <a href="{{.Base}}/">go to the dashboard</a>.</div>
{{else if .Res}}
<div class="box {{if eq .Res.Status "ok"}}okb{{else if eq .Res.Status "pending_confirm"}}warn{{else if eq .Res.Status "confirmed"}}okb{{else}}err{{end}}">
<strong>{{.Res.Action}}: {{.Res.Status}}</strong> ({{.Res.Code}})<br>{{.Res.Message}}</div>
{{if .NewToken}}<div class="box warn"><strong>New API token (shown once):</strong><br><code>{{.NewToken}}</code>
<p>The phone must scan the new QR code: <a href="{{.Base}}/qr">open the phone setup page</a>.</p></div>{{end}}
{{if .TokenGone}}<div class="box">The new token was already shown. The phone setup page still has the QR code.</div>{{end}}
{{if eq .Res.Status "pending_confirm"}}
<div class="box warn"><p>The change is undone in <strong id="count" data-left="{{.Remaining}}">{{.Remaining}}</strong> seconds unless you keep it.</p>
{{if .NewURL}}<p>Open the new address, sign in and press Keep: <code>{{.NewURL}}</code></p>{{end}}
<form method="post" action="{{.Base}}/do/confirm"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Keep the change</button></form></div>
<script nonce="{{.Nonce}}">
(function(){var e=document.getElementById("count");var n=parseInt(e.getAttribute("data-left"),10)||0;
var t=setInterval(function(){n--;if(n<=0){clearInterval(t);e.textContent="0";document.title="Reverting";setTimeout(function(){location.reload()},8000);return}e.textContent=String(n)},1000)})();
</script>{{end}}
{{if .Status}}<table><tr><th>Service</th><th>State</th><th>Health</th><th>Status</th><th>Image</th></tr>
{{range .Status.Containers}}<tr><td>{{.Service}}</td><td>{{.State}}</td><td>{{.Health}}</td><td>{{.Status}}</td><td>{{.Image}}</td></tr>{{end}}</table>
<p>Release: <code>{{.Status.Release.Tag}}</code>{{if .Status.Release.Previous}} (previous <code>{{.Status.Release.Previous}}</code>){{end}}</p>
{{if .Status.Pending}}<div class="box warn">A change ({{.Status.Pending.Action}}) is waiting for confirmation until {{.Status.Pending.Deadline}}.
<form method="post" action="{{.Base}}/do/confirm"><input type="hidden" name="csrf" value="{{.CSRF}}"><button type="submit">Keep the change</button></form></div>{{end}}{{end}}
{{end}}
<p><a href="{{.Base}}/">Back to the dashboard</a></p>

{{else}}
<p><a href="{{.Base}}/">Back to the dashboard</a></p>
{{end}}
</body></html>
`
