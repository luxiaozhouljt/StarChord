from ipaddress import ip_address
import re
from urllib.parse import urlsplit


FIELDS = ("PRIVACY_POLICY_URL", "ACCOUNT_DELETION_URL")


def public_links(env, *, required=True):
    names = ["STARCHORD_" + key for key in FIELDS]
    if not required and not any(env.get(name, "").strip() for name in names):
        return ()
    links = []
    for name in names:
        value = env.get(name, "").strip()
        error = f"Set {name} to a public HTTPS page without credentials, query or fragment"
        try:
            url = urlsplit(value)
            port = url.port
        except ValueError:
            raise ValueError(error) from None
        host = url.hostname or ""
        if (not value.startswith("https://") or not host or url.username is not None or url.netloc.endswith(":")
                or port == 0 or not value.isascii() or re.search(r"[\x00-\x20\x7f?#\\]", value)):
            raise ValueError(error)
        try:
            address = ip_address(host)
        except ValueError:
            reserved = ("localhost", "local", "example", "invalid", "test", "example.org", "example.com", "example.net")
            if ("." not in host or len(host) > 253 or host.split(".")[-1].isdigit()
                    or not all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label)
                               for label in host.split("."))
                    or any(host == suffix or host.endswith("." + suffix) for suffix in reserved)):
                raise ValueError(error)
        else:
            if not address.is_global or address.is_multicast:
                raise ValueError(error)
        links.append(value)
    return tuple(links)


def check_link_config(source, links):
    for key, value in zip(FIELDS, links or ("", "")):
        declarations = re.findall(rf'^\s*public static final String {key} = "([^"]*)";$', source, re.M)
        if declarations != [value]:
            raise ValueError(f"BuildConfig must match STARCHORD_{key}")


def dex_string(value):
    length = len(value)
    prefix = bytearray()
    while length >= 128:
        prefix.append((length & 127) | 128)
        length >>= 7
    prefix.append(length)
    return bytes(prefix) + value.encode("ascii") + b"\x00"


def check_links(archive, links, *, bundle=False):
    expected = {dex_string(url) for url in links}
    if not expected:
        return
    directory = "base/dex/" if bundle else ""
    for entry in archive.namelist():
        if re.fullmatch(directory + r"classes\d*\.dex", entry):
            data = archive.read(entry)
            expected = {item for item in expected if item not in data}
    if expected:
        raise ValueError("Configured public links missing from the package")
