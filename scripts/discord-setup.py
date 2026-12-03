#!/usr/bin/env python3
"""
One-time setup for the RuneDroid Discord server.

Builds the channels, forums, roles, rules, AutoMod filters, welcome screen and the
release feed webhook through Discord's API, using a bot you add to the server. Safe to
run again: anything that already exists (same name) is reused, not duplicated.

Needs only Python 3 (standard library). On Android: Termux → pkg install python.
Usage: python discord-setup.py   (it asks for the bot token; nothing is saved)
"""
import getpass
import json
import sys
import time
import urllib.error
import urllib.request

API = "https://discord.com/api/v10"
REPO = "https://github.com/adas111222333-hue/runedroid"
UA = "DiscordBot (%s, 1.0)" % REPO

# Permission bits
VIEW = 1 << 10
SEND = 1 << 11
REACT = 1 << 6
PUBLIC_THREADS = 1 << 35
PRIVATE_THREADS = 1 << 36
SEND_IN_THREADS = 1 << 38
KICK, BAN, AUDIT_LOG = 1 << 1, 1 << 2, 1 << 7
MANAGE_MESSAGES, MENTION_EVERYONE, MANAGE_NICKNAMES = 1 << 13, 1 << 17, 1 << 27
MANAGE_THREADS, MODERATE_MEMBERS = 1 << 34, 1 << 40

TEXT, CATEGORY, NEWS, FORUM = 0, 4, 5, 15

TOKEN = None


class ApiError(Exception):
    pass


def call(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    for _ in range(6):
        req = urllib.request.Request(API + path, data=data, method=method, headers={
            "Authorization": "Bot " + TOKEN,
            "User-Agent": UA,
            "Content-Type": "application/json",
        })
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                raw = r.read()
                return json.loads(raw) if raw else None
        except urllib.error.HTTPError as e:
            raw = e.read()
            try:
                err = json.loads(raw)
            except ValueError:
                err = {"message": raw.decode(errors="replace")[:200]}
            if e.code == 429:  # rate limited: wait as told, then try again
                time.sleep(float(err.get("retry_after", 2)) + 0.25)
                continue
            msg = err.get("message", "")
            if err.get("errors"):
                msg += " " + json.dumps(err["errors"])[:400]
            raise ApiError("%s %s → %d %s" % (method, path, e.code, msg))
    raise ApiError("%s %s → still rate limited" % (method, path))


def say(text):
    print(text, flush=True)


def ok(text):
    say("  ✔ " + text)


def warn(text):
    say("  ✖ " + text)


def snowflake(n=[0]):
    """A fresh id for new onboarding prompts/options."""
    n[0] += 1
    return str(((int(time.time() * 1000) - 1420070400000) << 22) + n[0])


# ---------------------------------------------------------------- texts

START_HERE = """**Welcome to RuneDroid** 👋
RuneDroid runs the normal, unmodified RuneLite on Android. Play with touch, a controller, or mouse and keyboard, even on a monitor or TV.

📥 **Download:** <{repo}/releases/latest>
📖 **How it works and how to install:** <{repo}#readme>

⚠️ **Account risk:** RuneDroid isnt made by or affiliated with Jagex or RuneLite, and Jagex hasnt approved it. Using it could get your account banned. Only use an account you can afford to lose. Youre responsible for your own account.

**Where to go**
❓ {help} Install problems, controls, anything
🐛 {bugs} Something broke? Share the log from the app
💡 {ideas} Ideas, vote with 👍
📸 {setups} Show your setup
📢 {news} New versions. Hit Follow to get them in your own server too"""

RULES = """**Rules**
1. Be chill. No harassment, hate or drama.
2. No botting, macros, cheats, RWT or selling/sharing accounts. RuneDroid doesnt do any of that and never will.
3. Never share your login. Nobody here will ever ask for it. Anyone who DMs you asking for it or to "verify" is scamming you.
4. Remove login info before posting logs. The share log button in the app already hides it.
5. Help in {help}, bugs in {bugs}, ideas in {ideas}.
6. Not affiliated with Jagex or RuneLite. You use RuneDroid at your own risk."""

HELP_GUIDE = """Ask anything about installing or using RuneDroid. One problem per post, pick a tag.
Say your device (phone/tablet model), Android version and RuneDroid version. If the game crashed or wont start, attach the log: Settings → Share log in the app (it hides your login).
When its fixed, add the Solved tag."""

BUG_GUIDE = """One bug per post, pick a tag. Please include:
• Device and Android version
• RuneDroid version (Settings → About)
• What you did, what happened, what you expected
• The log: Settings → Share log in the app (it hides your login)
• A screenshot or video if its visual"""

IDEA_GUIDE = """One idea per post. Search first, if someone already posted it give it a 👍 instead.
Just so you know: RuneDroid wont add anything that plays the game for you (macros, auto clicking, bots). One tap is always one click or key."""

WELCOME = "RuneDroid: unmodified RuneLite on Android. Downloads, help and updates."


# ---------------------------------------------------------------- setup

def main():
    global TOKEN
    say("RuneDroid Discord setup\n")
    TOKEN = getpass.getpass("Paste the bot token (hidden as you paste) and press Enter: ").strip()
    try:
        me = call("GET", "/users/@me")
    except ApiError as e:
        sys.exit("That token didnt work: %s" % e)
    say("Logged in as bot %s\n" % me["username"])

    guilds = call("GET", "/users/@me/guilds")
    while not guilds:
        say("The bot isnt in your server yet. Open this link, pick your server and tap Authorize:")
        say("  https://discord.com/oauth2/authorize?client_id=%s&scope=bot&permissions=8\n" % me["id"])
        input("Then press Enter here… ")
        guilds = call("GET", "/users/@me/guilds")
    if len(guilds) == 1:
        g = guilds[0]
    else:
        for i, gg in enumerate(guilds, 1):
            say("  %d. %s" % (i, gg["name"]))
        g = guilds[int(input("Which server? Number: ")) - 1]
    gid = g["id"]
    guild = call("GET", "/guilds/%s" % gid)
    say("Setting up %s\n" % guild["name"])

    channels = call("GET", "/guilds/%s/channels" % gid)
    roles = call("GET", "/guilds/%s/roles" % gid)
    everyone = gid  # the @everyone role has the server's id

    # ---- roles
    say("Roles")

    def role(name, perms=0, color=0, hoist=False):
        for r in roles:
            if r["name"].lower() == name.lower():
                ok("%s (already there)" % name)
                return r["id"]
        try:
            r = call("POST", "/guilds/%s/roles" % gid, {"name": name, "permissions": str(perms), "color": color,
                                                         "hoist": hoist, "mentionable": False})
            roles.append(r)
            ok(name)
            return r["id"]
        except ApiError as e:
            warn("%s: %s" % (name, e))
            return None

    mod = role("Mod", KICK | BAN | AUDIT_LOG | MANAGE_MESSAGES | MENTION_EVERYONE | MANAGE_NICKNAMES
               | MANAGE_THREADS | MODERATE_MEMBERS, 0xE67E22, True)
    helper = role("Helper", MANAGE_THREADS, 0x2ECC71, True)
    tester = role("Tester", 0, 0x3498DB)
    touch = role("Touch")
    pad = role("Controller")
    mkb = role("Mouse & keyboard")

    read_only = [{"id": everyone, "type": 0, "deny": str(SEND | PUBLIC_THREADS | PRIVATE_THREADS | SEND_IN_THREADS)}]
    staff_only = [{"id": everyone, "type": 0, "deny": str(VIEW)}]
    if mod:
        staff_only.append({"id": mod, "type": 0, "allow": str(VIEW | SEND)})

    def find(name, types):
        for c in channels:
            if c["name"].lower() == name.lower() and c["type"] in types:
                return c
        return None

    def channel(name, ctype, parent=None, fallback=None, **extra):
        """Reuses a channel with this name (moved under parent), or makes it."""
        types = (TEXT, NEWS) if ctype in (TEXT, NEWS) else (ctype,)
        c = find(name, types) or (find(name, (TEXT,)) if fallback is not None else None)
        if c:
            # Already there: only moved into place. Its topic, tags and posts stay as they are.
            if parent and c.get("parent_id") != parent:
                try:
                    c.update(call("PATCH", "/channels/%s" % c["id"], {"parent_id": parent}))
                except ApiError as e:
                    warn("%s: %s" % (name, e))
            ok("#%s (already there)" % name)
            return c
        body = {"name": name, "type": ctype}
        if parent:
            body["parent_id"] = parent
        body.update(extra)
        try:
            c = call("POST", "/guilds/%s/channels" % gid, body)
        except ApiError as e:
            if fallback is None:
                warn("#%s: %s" % (name, e))
                return None
            body["type"] = fallback  # e.g. forums need Community: a normal channel instead
            for k in ("available_tags", "default_reaction_emoji"):
                body.pop(k, None)
            if "topic" in body:
                body["topic"] = body["topic"][:1024]
            c = call("POST", "/guilds/%s/channels" % gid, body)
            warn("#%s made as a normal channel (%s)" % (name, e))
        channels.append(c)
        ok("#%s" % name)
        return c

    def category(name):
        c = find(name, (CATEGORY,))
        if c:
            return c["id"]
        c = call("POST", "/guilds/%s/channels" % gid, {"name": name, "type": CATEGORY})
        channels.append(c)
        return c["id"]

    # ---- channels that Community needs first
    say("\nChannels")
    info = category("📌 Info")
    community = category("💬 Community")
    helpcat = category("🛠 Help")
    staff = category("🔒 Staff")
    start = channel("start-here", TEXT, info, permission_overwrites=read_only,
                    topic="What RuneDroid is, the download, the account risk")
    rules = channel("rules", TEXT, info, permission_overwrites=read_only)
    modlog = channel("mod-log", TEXT, staff, permission_overwrites=staff_only,
                     topic="AutoMod alerts and Discord's community updates. Staff only.")

    # ---- Community mode
    say("\nCommunity mode")
    feats = list(guild.get("features", []))
    patch = {
        "verification_level": 2,          # Medium: account older than 5 minutes
        "explicit_content_filter": 2,     # scan media from everyone
        "default_message_notifications": 1,  # only mentions, nobody gets spammed
        "description": WELCOME,
    }
    if rules:
        patch["rules_channel_id"] = rules["id"]
    if modlog:
        patch["public_updates_channel_id"] = modlog["id"]
        patch["safety_alerts_channel_id"] = modlog["id"]
    if "COMMUNITY" not in feats:
        patch["features"] = feats + ["COMMUNITY"]
    try:
        call("PATCH", "/guilds/%s" % gid, patch)
        ok("on (verification Medium, notifications on mentions only)")
    except ApiError as e:
        patch.pop("safety_alerts_channel_id", None)
        try:
            call("PATCH", "/guilds/%s" % gid, patch)
            ok("on")
        except ApiError as e2:
            warn("couldnt turn it on: %s" % e2)
            warn("turn it on in the app: Server Settings → Enable Community, then run this again")

    # ---- the rest
    say("\nMore channels")
    news = channel("announcements", NEWS, info, fallback=TEXT, permission_overwrites=read_only,
                   topic="New RuneDroid versions, posted automatically from GitHub")
    general = channel("general", TEXT, community)
    setups = channel("setups", TEXT, community, topic="Show your RuneDroid setup: phone, tablet, monitor, controller. Screenshots welcome")
    help_ch = channel("help", FORUM, helpcat, fallback=TEXT, topic=HELP_GUIDE, available_tags=[
        {"name": "Install", "emoji_name": "📥"}, {"name": "Crash", "emoji_name": "💥"},
        {"name": "Controls", "emoji_name": "🎮"}, {"name": "Performance", "emoji_name": "⚡"},
        {"name": "Two clients", "emoji_name": "👥"}, {"name": "Other", "emoji_name": "❔"},
        {"name": "Solved", "emoji_name": "✅"}])
    bugs = channel("bug-reports", FORUM, helpcat, fallback=TEXT, topic=BUG_GUIDE, available_tags=[
        {"name": "Crash", "emoji_name": "💥"}, {"name": "Graphics", "emoji_name": "🖼️"},
        {"name": "Controls", "emoji_name": "🎮"}, {"name": "Sound", "emoji_name": "🔊"},
        {"name": "Other", "emoji_name": "❔"},
        {"name": "Fixed", "emoji_name": "✅", "moderated": True},
        {"name": "Cant reproduce", "emoji_name": "🤷", "moderated": True}])
    ideas = channel("feature-requests", FORUM, helpcat, fallback=TEXT, topic=IDEA_GUIDE,
                    default_reaction_emoji={"emoji_name": "👍"}, available_tags=[
        {"name": "Controls", "emoji_name": "🎮"}, {"name": "Display", "emoji_name": "🖥️"},
        {"name": "Two clients", "emoji_name": "👥"}, {"name": "Other", "emoji_name": "❔"},
        {"name": "Added", "emoji_name": "✅", "moderated": True},
        {"name": "Planned", "emoji_name": "🗓️", "moderated": True},
        {"name": "Not planned", "emoji_name": "🚫", "moderated": True}])

    # The template's empty "Text Channels" category goes once general has moved out.
    for c in list(channels):
        if c["type"] == CATEGORY and c["name"].lower() == "text channels":
            if not any(x.get("parent_id") == c["id"] for x in channels if x is not c):
                try:
                    call("DELETE", "/channels/%s" % c["id"])
                    channels.remove(c)
                except ApiError:
                    pass

    def mention(c):
        return "<#%s>" % c["id"] if c else "#?"

    names = {"help": mention(help_ch), "bugs": mention(bugs), "ideas": mention(ideas),
             "setups": mention(setups), "news": mention(news), "repo": REPO}

    # ---- posts
    say("\nPosts")

    def post_once(c, text, label):
        if not c:
            return
        try:
            old = call("GET", "/channels/%s/messages?limit=20" % c["id"]) or []
            if any(m["author"]["id"] == me["id"] for m in old):
                ok("%s (already posted)" % label)
                return
            m = call("POST", "/channels/%s/messages" % c["id"], {"content": text, "flags": 4})  # 4: no link previews
            for path in ("/channels/%s/messages/pins/%s", "/channels/%s/pins/%s"):
                try:
                    call("PUT", path % (c["id"], m["id"]))
                    break
                except ApiError:
                    continue
            ok(label)
        except ApiError as e:
            warn("%s: %s" % (label, e))

    post_once(start, START_HERE.format(**names), "start-here message")
    post_once(rules, RULES.format(**names), "rules message")

    # ---- welcome screen
    say("\nWelcome screen")
    wc = []
    for c, d, e in ((start, "Download and the account risk", "📌"), (help_ch, "Ask for help", "❓"),
                    (bugs, "Report a bug", "🐛"), (ideas, "Suggest something", "💡"), (setups, "Show your setup", "📸")):
        if c:
            wc.append({"channel_id": c["id"], "description": d, "emoji_name": e})
    try:
        call("PATCH", "/guilds/%s/welcome-screen" % gid, {"enabled": True, "description": WELCOME, "welcome_channels": wc})
        ok("on")
    except ApiError as e:
        warn(str(e))

    # ---- AutoMod
    say("\nAutoMod")
    try:
        existing = {r["name"] for r in call("GET", "/guilds/%s/auto-moderation/rules" % gid)}
    except ApiError:
        existing = set()

    def alert():
        return [{"type": 2, "metadata": {"channel_id": modlog["id"]}}] if modlog else []

    def automod(name, trigger, meta, actions):
        if name in existing:
            ok("%s (already there)" % name)
            return
        body = {"name": name, "event_type": 1, "trigger_type": trigger, "actions": actions, "enabled": True,
                "exempt_roles": [r for r in (mod,) if r]}
        if meta:
            body["trigger_metadata"] = meta
        try:
            call("POST", "/guilds/%s/auto-moderation/rules" % gid, body)
            ok(name)
        except ApiError as e:
            warn("%s: %s" % (name, e))

    block = lambda msg: {"type": 1, "metadata": {"custom_message": msg}}
    automod("Scams", 1, {"keyword_filter": [
        "free bond", "free bonds", "bond giveaway", "bonds giveaway", "gp giveaway", "free gp",
        "free membership", "verify your account", "verify your jagex", "free nitro", "nitro giveaway",
        "steam gift", "claim your reward", "dm me for gp"]},
        [block("Blocked, that looks like a scam. If it isnt, ask a mod."), *alert()])
    automod("Selling and RWT", 1, {"keyword_filter": [
        "sell gp", "selling gp", "buy gp", "buying gp", "selling gold", "buying gold",
        "selling account", "selling acc", "buying account", "buying acc", "account for sale", "rwt"]},
        [block("No buying or selling gold or accounts here."), *alert()])
    automod("Spam", 3, None, [block("Blocked as spam."), *alert()])
    automod("Mention spam", 5, {"mention_total_limit": 5, "mention_raid_protection_enabled": True},
            [block("Too many mentions."), {"type": 3, "metadata": {"duration_seconds": 600}}, *alert()])
    automod("Slurs and sexual content", 4, {"presets": [2, 3]}, [block("Not here."), *alert()])

    # ---- onboarding (optional: needs 7+ default channels, 5 you can talk in)
    say("\nOnboarding")
    defaults = [c["id"] for c in (start, rules, news, general, setups, help_ch, bugs, ideas) if c]
    prompts = []
    if touch and pad and mkb:
        prompts.append({"id": snowflake(), "type": 0, "title": "How do you play?", "single_select": False,
                        "required": False, "in_onboarding": True, "options": [
            {"id": snowflake(), "title": "Touch", "role_ids": [touch], "channel_ids": [], "emoji_name": "👆"},
            {"id": snowflake(), "title": "Controller", "role_ids": [pad], "channel_ids": [], "emoji_name": "🎮"},
            {"id": snowflake(), "title": "Mouse and keyboard", "role_ids": [mkb], "channel_ids": [], "emoji_name": "🖱️"}]})
    if tester and general:
        prompts.append({"id": snowflake(), "type": 0, "title": "Want to try new versions before everyone else?",
                        "single_select": True, "required": False, "in_onboarding": True, "options": [
            {"id": snowflake(), "title": "Yes, make me a tester", "role_ids": [tester], "channel_ids": [],
             "emoji_name": "🧪"},
            {"id": snowflake(), "title": "No thanks", "role_ids": [], "channel_ids": [general["id"]],
             "emoji_name": "👋"}]})
    try:
        call("PUT", "/guilds/%s/onboarding" % gid, {"prompts": prompts, "default_channel_ids": defaults,
                                                    "enabled": True, "mode": 0})
        ok("on: how they play (role) and tester sign-up")
    except ApiError as e:
        warn("skipped (%s). You can set it up in Server Settings → Onboarding." % e)

    # ---- release feed
    say("\nRelease feed")
    hook_url = None
    if news:
        try:
            hooks = call("GET", "/channels/%s/webhooks" % news["id"])
            h = next((x for x in hooks if x.get("name") == "GitHub releases" and x.get("token")), None)
            if not h:
                h = call("POST", "/channels/%s/webhooks" % news["id"], {"name": "GitHub releases"})
            hook_url = "https://discord.com/api/webhooks/%s/%s/github" % (h["id"], h["token"])
            ok("webhook ready")
        except ApiError as e:
            warn(str(e))

    # ---- invite
    invite = None
    if start:
        try:
            inv = call("POST", "/channels/%s/invites" % start["id"], {"max_age": 0, "max_uses": 0, "unique": False})
            invite = "https://discord.gg/%s" % inv["code"]
        except ApiError as e:
            warn("invite: %s" % e)

    say("\n==== Done ====\n")
    if invite:
        say("Invite link (never expires):\n  %s\n" % invite)
    if hook_url:
        say("Last step, so new releases post in #announcements by themselves:")
        say("  1. Open %s/settings/hooks/new" % REPO)
        say("  2. Payload URL:  %s" % hook_url)
        say("  3. Content type: application/json")
        say("  4. Which events: Let me select → tick only Releases (untick Pushes)")
        say("  5. Add webhook")
        say("  Keep that URL private: anyone with it can post in #announcements.\n")
    say("Then in the Discord developer portal, open your bot → Bot → Reset Token (dont copy it).")
    say("That kills the token you pasted here. The bot can stay in the server, it does nothing on its own.")
    say("Set the server icon in the app: Server Settings → Overview.")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        say("\nStopped.")
