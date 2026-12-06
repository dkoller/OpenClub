#!/usr/bin/env python3
"""Reads and validates the demo config (dev/deployment/demo.example.yaml) for the deployment scripts.

  python3 dev/deployment/demo-config.py check        validate and print a summary (no secrets exist in it)
  python3 dev/deployment/demo-config.py get KEY      print one value: clubHost, idHost, adminEmail,
                                                     envDirectory, clubName, emailSender (empty if unset)
                                                     emailApp ("true" when the app sends email too),
                                                     backupDirectory or backupRecipient (empty if unset),
                                                     lookColour, lookAccent, lookLogo or lookLogoType (empty if unset),
                                                     lookHeading ("standard" or "slab"), lookButtons ("standard" or "pill")

The file is OPENCLUB_DEMO_CONFIG, or /etc/openclub/demo.yaml. Unknown keys and invalid values are errors, so a
typo cannot silently fall back to a default.
"""
import os
import re
import sys

DEFAULT_PATH = "/etc/openclub/demo.yaml"
HOST = re.compile(r"^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")
EMAIL = re.compile(r"^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$")
PATH = re.compile(r"^/[A-Za-z0-9._/-]+$")
KEYS = {"clubHost", "idHost", "adminEmail", "envDirectory", "clubName", "email", "push", "backup", "look"}
COLOUR = re.compile(r"^#[0-9a-f]{6}$")
MAX_LOGO_BYTES = 200 * 1024
# An age public key (age-keygen -y); the private key never comes near the server.
AGE_RECIPIENT = re.compile(r"^age1[02-9ac-hj-np-z]{58}$")


def fail(message):
    print(f"Demo config: {message}", file=sys.stderr)
    sys.exit(2)


def load(path):
    try:
        import yaml
    except ImportError:
        fail("PyYAML is missing; install it with: apt-get install -y python3-yaml")
    if not os.path.isfile(path):
        fail(f"{path} not found; copy dev/deployment/demo.example.yaml there and edit it")
    with open(path, encoding="utf-8") as handle:
        class UniqueKeyLoader(yaml.SafeLoader):
            """Rejects a setting written twice, where plain YAML would silently keep the last one."""

        def unique_mapping(loader, node, deep=False):
            keys = [loader.construct_object(key, deep=deep) for key, _ in node.value]
            duplicates = sorted({str(key) for key in keys if keys.count(key) > 1})
            if duplicates:
                fail(f"setting(s) written twice: {', '.join(duplicates)}")
            return loader.construct_mapping(node, deep=deep)

        UniqueKeyLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, unique_mapping)
        try:
            data = yaml.load(handle, Loader=UniqueKeyLoader)
        except yaml.YAMLError as error:
            fail(f"{path} is not valid YAML ({error.__class__.__name__})")
    if not isinstance(data, dict):
        fail(f"{path} must be a mapping of settings")
    unknown = sorted(set(map(str, data)) - KEYS)
    if unknown:
        fail(f"unknown setting(s): {', '.join(unknown)}")

    def text(key, default=None):
        value = data.get(key, default)
        if value is None:
            fail(f"{key} is required")
        if not isinstance(value, str):
            fail(f"{key} must be text")
        return value.strip()

    config = {
        "clubHost": text("clubHost"),
        "idHost": text("idHost"),
        "adminEmail": text("adminEmail"),
        "envDirectory": text("envDirectory", "/opt/openclub-demo-env"),
        "clubName": text("clubName", "Demo Club"),
        "emailSender": "",
        "emailApp": "",
        "pushHosts": "",
        "backupDirectory": "",
        "backupRecipient": "",
        "lookColour": "",
        "lookAccent": "",
        "lookHeading": "standard",
        "lookButtons": "standard",
        "lookLogo": "",
        "lookLogoType": "",
    }
    for key in ("clubHost", "idHost"):
        if not HOST.match(config[key]):
            fail(f"{key} must be a lowercase DNS name such as club.example.ch")
    if config["clubHost"] == config["idHost"]:
        fail("clubHost and idHost must differ")
    if not EMAIL.match(config["adminEmail"]):
        fail("adminEmail must be an email address")
    # Written unquoted into .env and used as a Compose bind-mount source: no spaces, $, # or quotes.
    if not PATH.match(config["envDirectory"]) or "/../" in config["envDirectory"] + "/":
        fail("envDirectory must be an absolute path of letters, digits, '.', '_', '-' and '/'")
    if not 1 <= len(config["clubName"]) <= 200 or "\n" in config["clubName"]:
        fail("clubName must be 1 to 200 characters on one line")
    email = data.get("email")
    if email is not None:
        if not isinstance(email, dict) or set(map(str, email)) not in ({"sender"}, {"sender", "app"}):
            fail("email must contain sender and optionally app")
        sender = email["sender"]
        if not isinstance(sender, str) or not EMAIL.match(sender.strip()):
            fail("email.sender must be an email address")
        config["emailSender"] = sender.strip()
        if "app" in email:
            if not isinstance(email["app"], bool):
                fail("email.app must be true or false")
            config["emailApp"] = "true" if email["app"] else ""
    push = data.get("push")
    if push is not None:
        if not isinstance(push, dict) or set(map(str, push)) != {"hosts"} or not isinstance(push["hosts"], list) or not push["hosts"]:
            fail("push must contain exactly: hosts (a list of push service host names)")
        hosts = []
        for host in push["hosts"]:
            name = str(host).strip().lower()
            if not HOST.match(name.lstrip(".")):
                fail("push.hosts must be host names such as fcm.googleapis.com or .push.apple.com")
            hosts.append(name)
        config["pushHosts"] = ",".join(hosts)
    backup = data.get("backup")
    if backup is not None:
        if not isinstance(backup, dict) or set(map(str, backup)) != {"directory", "recipient"}:
            fail("backup must contain exactly: directory, recipient")
        directory, recipient = str(backup["directory"]).strip(), str(backup["recipient"]).strip()
        if not PATH.match(directory) or "/../" in directory + "/":
            fail("backup.directory must be an absolute path of letters, digits, '.', '_', '-' and '/'")
        if not AGE_RECIPIENT.match(recipient):
            fail("backup.recipient must be an age public key (age1…, from age-keygen -y)")
        config["backupDirectory"], config["backupRecipient"] = directory, recipient
    look = data.get("look")
    if look is not None:
        # The club's colours, style and logo for a demo (apply-demo-look.sh), checked as the app checks them (OpenAPI 1.48.0-1.50.0).
        if not isinstance(look, dict) or not set(map(str, look)) or not set(map(str, look)) <= {"colour", "accent", "heading", "buttons", "logo"}:
            fail("look must contain colour, accent, heading, buttons, logo or any of them")
        if "colour" in look:
            colour = str(look["colour"]).strip().lower()
            if not COLOUR.match(colour) or contrast_with_white(colour) < 4.5:
                fail("look.colour must be #rrggbb on which white text is readable (contrast 4.5:1)")
            config["lookColour"] = colour
        if "accent" in look:
            accent = str(look["accent"]).strip().lower()
            if not COLOUR.match(accent):
                fail("look.accent must be #rrggbb")
            config["lookAccent"] = accent
        for key, field, allowed in (("heading", "lookHeading", ("standard", "slab")), ("buttons", "lookButtons", ("standard", "pill"))):
            if key in look:
                value = str(look[key]).strip()
                if value not in allowed:
                    fail(f"look.{key} must be one of: {', '.join(allowed)}")
                config[field] = value
        if "logo" in look:
            logo = str(look["logo"]).strip()
            if not PATH.match(logo) or "/../" in logo + "/" or not os.path.isfile(logo):
                fail("look.logo must be the absolute path of an existing file")
            with open(logo, "rb") as handle:
                head = handle.read(8)
            size = os.path.getsize(logo)
            kind = ("image/png" if head == b"\x89PNG\r\n\x1a\n" else
                    "image/jpeg" if head[:3] == b"\xff\xd8\xff" else "")
            if not kind or not 0 < size <= MAX_LOGO_BYTES:
                fail("look.logo must be a PNG or JPEG of at most 200 KB")
            config["lookLogo"], config["lookLogoType"] = logo, kind
    return config


def contrast_with_white(hex_colour):
    """WCAG contrast of white text on #rrggbb, as the app computes it."""
    def channel(index):
        value = int(hex_colour[index:index + 2], 16) / 255
        return value / 12.92 if value <= 0.03928 else ((value + 0.055) / 1.055) ** 2.4
    luminance = 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
    return 1.05 / (luminance + 0.05)


def main(argv):
    path = os.environ.get("OPENCLUB_DEMO_CONFIG") or DEFAULT_PATH
    if argv == ["check"]:
        config = load(path)
        print(f"{path}: app https://{config['clubHost']}, identity https://{config['idHost']}, "
              f"secrets in {config['envDirectory']}, club \"{config['clubName']}\", "
              f"email {'via ' + config['emailSender'] + (' for Rauthy and the app' if config['emailApp'] else ' for Rauthy') if config['emailSender'] else 'off'}, "
              f"push {'to ' + config['pushHosts'] if config['pushHosts'] else 'off'}, "
              f"backups {'to ' + config['backupDirectory'] if config['backupDirectory'] else 'off'}, "
              f"look {'set' if config['lookColour'] or config['lookAccent'] or config['lookLogo'] or config['lookHeading'] != 'standard' or config['lookButtons'] != 'standard' else 'default'}")
    elif len(argv) == 2 and argv[0] == "get":
        config = load(path)
        if argv[1] not in config:
            fail(f"unknown key {argv[1]}")
        print(config[argv[1]])
    else:
        print(__doc__.strip(), file=sys.stderr)
        sys.exit(2)


if __name__ == "__main__":
    main(sys.argv[1:])
