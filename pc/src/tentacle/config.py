"""Centralised configuration. Every tunable of tentacle is defined here and
loaded from one TOML file (see config.example.toml). Modules receive these
dataclasses; they must not read environment variables or config files
themselves."""
from __future__ import annotations

import dataclasses
import math
import os
import re
import shlex
import tomllib
from dataclasses import dataclass, field
from importlib import resources
from pathlib import Path
from typing import Any


class ConfigError(Exception):
    pass


def _expand(p: str) -> str:
    return os.path.expandvars(os.path.expanduser(p)) if p else p


@dataclass
class PhoneConfig:
    url: str = ""
    urls: list[str] = field(default_factory=list)  # ordered candidates; non-empty replaces url
    token: str = ""
    token_file: str = ""
    token_env: str = ""
    timeout_s: float = 20
    find_timeout_s: float = 120
    use_system_proxy: bool = False

    def resolved_token(self) -> str:
        if self.token:
            return self.token
        if self.token_env:
            v = os.environ.get(self.token_env, "")
            if v:
                return v.strip()
        if self.token_file:
            p = Path(_expand(self.token_file))
            if p.is_file():
                return p.read_text(encoding="utf-8").strip()
        return ""


@dataclass
class StorageConfig:
    data_dir: str = "~/.local/share/tentacle"

    @property
    def path(self) -> Path:
        return Path(_expand(self.data_dir))


@dataclass
class SourceConfig:
    name: str
    path: str
    extensions: list[str] = field(default_factory=lambda: ["aac", "m4a", "mp3", "amr", "wav", "ogg", "opus"])
    name_pattern: str = ""
    ts_format: str = "%Y%m%d%H%M%S"
    min_age_s: int = 60


@dataclass
class CallsConfig:
    timezone: str = ""


@dataclass
class AsrConfig:
    backend: str = "funasr"
    language: str = "zh"
    model: str = ""
    diarize: bool = True
    device: str = "auto"
    compute_type: str = "auto"
    initial_prompt: str = ""
    hotwords: list[str] = field(default_factory=list)
    command: list[str] = field(default_factory=list)


@dataclass
class NotifyConfig:
    question_command: str = ""
    question_timeout_s: float = 300

    def __post_init__(self) -> None:
        if not isinstance(self.question_command, str):
            raise ConfigError("[notify] question_command must be a string")
        if (isinstance(self.question_timeout_s, bool)
                or not isinstance(self.question_timeout_s, (int, float))
                or not math.isfinite(self.question_timeout_s)
                or self.question_timeout_s <= 0):
            raise ConfigError("[notify] question_timeout_s must be a positive finite number")
        try:
            shlex.split(self.question_command)
        except ValueError as exc:
            raise ConfigError(f"[notify] invalid question_command: {exc}") from exc

    @property
    def question_argv(self) -> list[str]:
        return shlex.split(self.question_command)


_DEFAULT_REQUEST_PROTECTED = [
    ".github/**",
    "**/*.jks",
    "**/*.keystore",
    "**/*.p12",
    "android/app/src/main/kotlin/dev/tentacle/update/**",
    "android/core/src/main/kotlin/dev/tentacle/core/Tokens.kt",
]


@dataclass
class RequestsConfig:
    command: str = ""
    shell: list[str] = field(default_factory=lambda: ["bash", "-lc"])
    repo: str = ""
    base: str = ""
    push_remote: str = "origin"
    pr_repo: str = ""
    fork_repo: str = ""
    fork_release: str = ""
    review_command: str = ""
    handler: str = ""               # machine id of the computer that processes requests; empty = any
    issues: bool = False            # track each request in a GitHub issue (docs/REQUESTS.md "Issues")
    release: str = ""
    test: str = ""
    push: str = "git push"
    timeout_s: float = 7200
    prompt_template: str = ""
    protected: list[str] = field(default_factory=lambda: list(_DEFAULT_REQUEST_PROTECTED))

    def __post_init__(self) -> None:
        string_fields = ("command", "repo", "base", "push_remote", "pr_repo",
                         "fork_repo", "fork_release", "review_command", "release",
                         "test", "push", "prompt_template", "handler")
        for name in string_fields:
            if not isinstance(getattr(self, name), str):
                raise ConfigError(f"[requests] {name} must be a string")
        if self.handler:
            _check_machine_id(self.handler, "requests", "handler")
        if not isinstance(self.issues, bool):
            raise ConfigError("[requests] issues must be true or false")
        if not self.push.strip():
            raise ConfigError("[requests] push must not be empty")
        if not self.push_remote.strip():
            raise ConfigError("[requests] push_remote must not be empty")
        if (not isinstance(self.shell, list) or not self.shell
                or not all(isinstance(part, str) and part for part in self.shell)):
            raise ConfigError("[requests] shell must be a non-empty array of non-empty strings")
        if (isinstance(self.timeout_s, bool) or not isinstance(self.timeout_s, (int, float))
                or not math.isfinite(self.timeout_s) or self.timeout_s <= 0):
            raise ConfigError("[requests] timeout_s must be a positive finite number")
        if not isinstance(self.protected, list) or not all(isinstance(item, str) for item in self.protected):
            raise ConfigError("[requests] protected must be an array of strings")

    @property
    def repo_path(self) -> Path | None:
        return Path(_expand(self.repo)) if self.repo else None

    @property
    def fork_repo_path(self) -> Path | None:
        return Path(_expand(self.fork_repo)) if self.fork_repo else None

    @property
    def prompt_template_path(self) -> Path | None:
        return Path(_expand(self.prompt_template)) if self.prompt_template else None


def _check_str_fields(obj, where: str, names: tuple[str, ...]) -> None:
    for name in names:
        if not isinstance(getattr(obj, name), str):
            raise ConfigError(f"[{where}] {name} must be a string")


def _check_positive(value, where: str, name: str, *, integer: bool = False) -> None:
    kinds = (int,) if integer else (int, float)
    if (isinstance(value, bool) or not isinstance(value, kinds)
            or (not integer and not math.isfinite(value)) or value <= 0):
        raise ConfigError(f"[{where}] {name} must be a positive {'integer' if integer else 'number'}")


MACHINE_ID_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?$")


def machine_id_from(name: str) -> str:
    """A console machine id from a host or display name: lower-case letters, digits and dashes."""
    slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")[:40].strip("-")
    return slug or "computer"


def this_machine_id(cfg: "Config") -> str:
    """This computer's id, shared by the console and request routing: `[console.agent]
    machine_id`, else derived from the host name."""
    import socket
    return cfg.console.agent.machine_id or machine_id_from(socket.gethostname() or "")


def _check_machine_id(value: str, where: str, name: str) -> None:
    if not MACHINE_ID_RE.match(value):
        raise ConfigError(f"[{where}] {name} must be 1-40 lower-case letters, digits or '-' "
                          f"(not starting or ending with '-')")


@dataclass
class ConsoleRelayConfig:
    """`tentacle console relay`: the web console's login page, static files and
    the forwarder between browsers and the console agents (one per computer). Stores no session content."""
    listen: str = "127.0.0.1:8770"
    base_path: str = "/"
    password_hash: str = ""         # `tentacle console password`
    agent_token_sha256: str = ""    # `tentacle console token`
    state_dir: str = ""             # login cookies; empty = <storage.data_dir>/console-relay
    pages_dir: str = ""             # optional static pages served at <base>pages/<name>/ to logged-in users
    login_days: int = 90
    max_upload_mb: int = 30
    legacy_machine_id: str = "computer"   # machine id for older agents that send none

    def __post_init__(self) -> None:
        where = "console.relay"
        _check_str_fields(self, where, ("listen", "base_path", "password_hash", "agent_token_sha256", "state_dir",
                                        "pages_dir", "legacy_machine_id"))
        _check_machine_id(self.legacy_machine_id, where, "legacy_machine_id")
        host, sep, port = self.listen.rpartition(":")
        if not sep or not host or not port.isdigit() or not 0 <= int(port) < 65536:
            raise ConfigError(f"[{where}] listen must be HOST:PORT")
        if not self.base_path.startswith("/"):
            raise ConfigError(f"[{where}] base_path must start with /")
        if not self.base_path.endswith("/"):
            self.base_path += "/"
        _check_positive(self.login_days, where, "login_days", integer=True)
        _check_positive(self.max_upload_mb, where, "max_upload_mb", integer=True)

    @property
    def host(self) -> str:
        return self.listen.rpartition(":")[0].strip("[]")

    @property
    def port(self) -> int:
        return int(self.listen.rpartition(":")[2])


@dataclass
class ConsoleLaunch:
    """A named command the console may start as a background session."""
    name: str
    command: str


@dataclass
class ConsoleAgentConfig:
    """`tentacle console agent`: runs on the computer with the AI agent sessions."""
    relay_url: str = ""             # the console's web address, e.g. https://example.com/console/
    display_name: str = ""          # console label; empty = system friendly name or host name
    machine_id: str = ""            # this computer's stable id in the console; empty = from the host name
    token: str = ""
    token_file: str = ""
    token_env: str = ""
    use_system_proxy: bool = False
    codex_dirs: list[str] = field(default_factory=lambda: ["~/.codex"])
    claude_dirs: list[str] = field(default_factory=lambda: ["~/.claude"])
    claude_dir_labels: dict[str, str] = field(default_factory=dict)   # e.g. {"~/.claude-work" = "work"}
    antigravity_dirs: list[str] = field(default_factory=list)         # e.g. ["~/.gemini/antigravity-cli"]
    antigravity_dir_labels: dict[str, str] = field(default_factory=dict)  # e.g. {"~/.gemini/antigravity-cli" = "agy"}
    antigravity_quota_file: str = ""   # optional cached 4-bucket Antigravity quota JSON
    launch_shell: list[str] = field(default_factory=lambda: ["bash", "-ic"])
    launch: list[Any] = field(default_factory=lambda: [ConsoleLaunch("claude", "claude")])
    dir_roots: list[str] = field(default_factory=list)
    background_tmux_socket: str = "tentacle-console"
    max_background: int = 6
    window_command: list[str] = field(default_factory=list)   # opens a terminal window; {cwd} {script} {command}
    upload_dir: str = ""            # empty = <storage.data_dir>/console-uploads
    usage_dir: str = ""             # status-line usage snapshots, one <session id>.json each; empty = no usage bars
    tab_titles_command: list[str] = field(default_factory=list)  # optional terminal-tab snapshot adapter
    title_command: list[str] = field(default_factory=list)       # optional short-title generator (JSON stdin)
    hold_s: float = 5

    def __post_init__(self) -> None:
        where = "console.agent"
        _check_str_fields(self, where, ("relay_url", "display_name", "machine_id", "token", "token_file",
                                        "token_env", "background_tmux_socket", "upload_dir", "usage_dir",
                                        "antigravity_quota_file"))
        if self.machine_id:
            _check_machine_id(self.machine_id, where, "machine_id")
        if not isinstance(self.use_system_proxy, bool):
            raise ConfigError(f"[{where}] use_system_proxy must be true or false")
        for name in ("claude_dirs", "codex_dirs", "antigravity_dirs", "dir_roots"):
            value = getattr(self, name)
            if not isinstance(value, list) or not all(isinstance(x, str) and x for x in value):
                raise ConfigError(f"[{where}] {name} must be an array of non-empty strings")
        for name in ("claude_dir_labels", "antigravity_dir_labels"):
            value = getattr(self, name)
            if (not isinstance(value, dict)
                    or not all(isinstance(k, str) and isinstance(v, str) for k, v in value.items())):
                raise ConfigError(f"[{where}] {name} must be a table of strings")
        if (not isinstance(self.launch_shell, list) or not self.launch_shell
                or not all(isinstance(x, str) and x for x in self.launch_shell)):
            raise ConfigError(f"[{where}] launch_shell must be a non-empty array of non-empty strings")
        if not isinstance(self.launch, list):
            raise ConfigError(f"[{where}] launch must be an array of tables")
        items = []
        for i, item in enumerate(self.launch):
            if isinstance(item, dict):
                item = _build(ConsoleLaunch, item, f"{where}.launch[{i}]")
            if (not isinstance(item, ConsoleLaunch) or not isinstance(item.name, str)
                    or not isinstance(item.command, str) or not item.name.strip() or not item.command.strip()):
                raise ConfigError(f"[{where}.launch[{i}]] needs a non-empty name and command")
            items.append(item)
        if len({x.name for x in items}) != len(items):
            raise ConfigError(f"[{where}] launch names must be unique")
        self.launch = items
        if not isinstance(self.window_command, list) or not all(isinstance(x, str) for x in self.window_command):
            raise ConfigError(f"[{where}] window_command must be an array of strings")
        for name in ("tab_titles_command", "title_command"):
            value = getattr(self, name)
            if not isinstance(value, list) or not all(isinstance(x, str) and x for x in value):
                raise ConfigError(f"[{where}] {name} must be an array of non-empty strings")
        if self.window_command and not any(
                k in x for x in self.window_command for k in ("{script}", "{command}")):
            raise ConfigError(f"[{where}] window_command must contain {{script}} or {{command}}")
        if not self.background_tmux_socket or "/" in self.background_tmux_socket:
            raise ConfigError(f"[{where}] background_tmux_socket must be a plain name")
        _check_positive(self.max_background, where, "max_background", integer=True)
        if (isinstance(self.hold_s, bool) or not isinstance(self.hold_s, (int, float))
                or not math.isfinite(self.hold_s) or self.hold_s < 0):
            raise ConfigError(f"[{where}] hold_s must be a non-negative number")

    def resolved_token(self) -> str:
        return PhoneConfig(token=self.token, token_file=self.token_file,
                           token_env=self.token_env).resolved_token()

    @property
    def claude_dir_patterns(self) -> list[str]:
        return [_expand(p) for p in self.claude_dirs]

    @property
    def antigravity_dir_patterns(self) -> list[str]:
        return [_expand(p) for p in self.antigravity_dirs]

    def label_for(self, claude_dir: str) -> str:
        """Display name of a Claude config dir: its configured label, else its name without the dot."""
        real = os.path.realpath(claude_dir)
        for k, v in self.claude_dir_labels.items():
            if os.path.realpath(_expand(k)) == real:
                return v
        return os.path.basename(claude_dir.rstrip("/")).lstrip(".") or claude_dir

    def ag_label_for(self, ag_dir: str) -> str:
        """Display name of an Antigravity data dir: its configured label, else its basename without leading dot."""
        real = os.path.realpath(ag_dir)
        for k, v in self.antigravity_dir_labels.items():
            if os.path.realpath(_expand(k)) == real:
                return v
        return os.path.basename(ag_dir.rstrip("/")).lstrip(".") or ag_dir

    @property
    def usage_path(self) -> str:
        return _expand(self.usage_dir)

    @property
    def antigravity_quota_path(self) -> str:
        return _expand(self.antigravity_quota_file)

    @property
    def dir_root_paths(self) -> list[str]:
        return [_expand(p) for p in self.dir_roots]


@dataclass
class ConsoleConfig:
    relay: ConsoleRelayConfig = field(default_factory=ConsoleRelayConfig)
    agent: ConsoleAgentConfig = field(default_factory=ConsoleAgentConfig)


def _build_console(data: Any) -> ConsoleConfig:
    if not isinstance(data, dict):
        raise ConfigError("[console] must be a table")
    unknown = set(data) - {"relay", "agent"}
    if unknown:
        raise ConfigError(f"[console] unknown key(s): {', '.join(sorted(unknown))}")
    return ConsoleConfig(
        relay=_build(ConsoleRelayConfig, data.get("relay", {}), "console.relay"),
        agent=_build(ConsoleAgentConfig, data.get("agent", {}), "console.agent"),
    )


PHONE_NAME_RE = re.compile(r"^[A-Za-z0-9_-]{1,40}$")
DEFAULT_PHONE = "default"   # the name of the [phone] section on the command line


def _build_phones(data: Any) -> dict[str, PhoneConfig]:
    if not isinstance(data, dict):
        raise ConfigError("[phones] must be a table of [phones.<name>] tables")
    out = {}
    for name, table in data.items():
        if not PHONE_NAME_RE.match(name) or name == DEFAULT_PHONE:
            raise ConfigError(f"[phones.{name}]: a phone name is 1-40 letters, digits, '-' or '_', "
                              f"and not {DEFAULT_PHONE!r} (that is [phone])")
        out[name] = _build(PhoneConfig, table, f"phones.{name}")
    return out


@dataclass
class Config:
    phone: PhoneConfig = field(default_factory=PhoneConfig)    # the default phone; --phone NAME swaps in phones[NAME]
    phones: dict[str, PhoneConfig] = field(default_factory=dict)
    storage: StorageConfig = field(default_factory=StorageConfig)
    sources: list[SourceConfig] = field(default_factory=list)
    calls: CallsConfig = field(default_factory=CallsConfig)
    asr: AsrConfig = field(default_factory=AsrConfig)
    notify: NotifyConfig = field(default_factory=NotifyConfig)
    requests: RequestsConfig = field(default_factory=RequestsConfig)
    console: ConsoleConfig = field(default_factory=ConsoleConfig)
    path: Path | None = None  # file this config was loaded from

    @property
    def data_dir(self) -> Path:
        return self.storage.path


_SECTIONS = {
    "phone": PhoneConfig, "storage": StorageConfig, "calls": CallsConfig,
    "asr": AsrConfig, "notify": NotifyConfig, "requests": RequestsConfig,
}


def _build(cls: type, data: Any, where: str):
    if not isinstance(data, dict):
        raise ConfigError(f"[{where}] must be a table")
    known = {f.name for f in dataclasses.fields(cls)}
    unknown = set(data) - known
    if unknown:
        raise ConfigError(f"[{where}] unknown key(s): {', '.join(sorted(unknown))}")
    try:
        return cls(**data)
    except TypeError as e:
        raise ConfigError(f"[{where}] {e}") from e


def default_config_path() -> Path:
    env = os.environ.get("TENTACLE_CONFIG")
    if env:
        return Path(_expand(env))
    base = os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config")
    return Path(base) / "tentacle" / "config.toml"


def example_text() -> str:
    return resources.files("tentacle").joinpath("config.example.toml").read_text(encoding="utf-8")


def from_dict(data: dict) -> Config:
    unknown = set(data) - set(_SECTIONS) - {"sources", "console", "phones"}
    if unknown:
        raise ConfigError(f"unknown section(s): {', '.join(sorted(unknown))}")
    kwargs: dict[str, Any] = {k: _build(cls, data[k], k) for k, cls in _SECTIONS.items() if k in data}
    srcs = data.get("sources", [])
    if not isinstance(srcs, list):
        raise ConfigError("[[sources]] must be an array of tables")
    if "console" in data:
        kwargs["console"] = _build_console(data["console"])
    if "phones" in data:
        kwargs["phones"] = _build_phones(data["phones"])
    kwargs["sources"] = [_build(SourceConfig, s, f"sources[{i}]") for i, s in enumerate(srcs)]
    names = [s.name for s in kwargs["sources"]]
    if len(names) != len(set(names)):
        raise ConfigError("source names must be unique")
    return Config(**kwargs)


def load(path: str | Path | None = None) -> Config:
    """Load config. A missing file yields the built-in defaults of
    config.example.toml (so read-only commands work before `tentacle config init`)."""
    p = Path(_expand(str(path))) if path else default_config_path()
    if p.is_file():
        try:
            data = tomllib.loads(p.read_text(encoding="utf-8"))
        except tomllib.TOMLDecodeError as e:
            raise ConfigError(f"{p}: {e}") from e
    else:
        if path:
            raise ConfigError(f"config file not found: {p}")
        data = tomllib.loads(example_text())
    cfg = from_dict(data)
    cfg.path = p
    return cfg


def init(path: str | Path | None = None, *, force: bool = False) -> Path:
    p = Path(_expand(str(path))) if path else default_config_path()
    if p.exists() and not force:
        raise ConfigError(f"{p} already exists (use --force to overwrite)")
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(example_text(), encoding="utf-8")
    os.chmod(p, 0o600)
    return p


def set_values(path: Path, section: str, values: dict[str, Any]) -> None:
    """Minimal in-place TOML editor for flat `key = value` lines inside one
    [section]; used by `tentacle pair`. Keeps comments and everything else."""
    import json
    lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
    out, in_sec, done = [], False, set()
    for line in lines:
        s = line.strip()
        if s.startswith("["):
            if in_sec:
                out += [f"{k} = {json.dumps(v)}" for k, v in values.items() if k not in done]
                done |= set(values)
            in_sec = s == f"[{section}]"
            out.append(line)
            continue
        key = s.split("=", 1)[0].strip() if "=" in s and not s.startswith("#") else None
        if in_sec and key in values:
            comment = ""
            if "#" in line.split("=", 1)[1]:
                comment = "   " + line[line.index("#", line.index("=")):]
            out.append(f"{key} = {json.dumps(values[key], ensure_ascii=False)}{comment}")
            done.add(key)
        else:
            out.append(line)
    if in_sec:
        out += [f"{k} = {json.dumps(v)}" for k, v in values.items() if k not in done]
        done |= set(values)
    if not done:
        out += ["", f"[{section}]"] + [f"{k} = {json.dumps(v)}" for k, v in values.items()]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(out) + "\n", encoding="utf-8")
    os.chmod(path, 0o600)


def phone_section(name: str | None) -> str:
    """Config section of a phone chosen with --phone: [phone] by default, else [phones.<name>]."""
    if not name or name == DEFAULT_PHONE:
        return "phone"
    if not PHONE_NAME_RE.match(name):
        raise ConfigError(f"invalid phone name {name!r}: use 1-40 letters, digits, '-' or '_'")
    return f"phones.{name}"


def select_phone(cfg: Config, name: str | None) -> None:
    """Apply ``--phone NAME`` (or $TENTACLE_PHONE): that phone becomes ``cfg.phone`` for this command,
    and its downloads and caches go to ``<data_dir>/phones/NAME`` so phones never share them."""
    if phone_section(name) == "phone":
        return
    if name not in cfg.phones:
        known = ", ".join([DEFAULT_PHONE, *sorted(cfg.phones)])
        raise ConfigError(f"no phone named {name!r} (configured: {known}); pair it with "
                          f"`tentacle --phone {name} pair '<link>'`")
    cfg.phone = cfg.phones[name]
    cfg.storage = dataclasses.replace(cfg.storage, data_dir=str(cfg.storage.path / "phones" / name))


def override_url(cfg: Config, url: str | None) -> None:
    """Apply a command-line ``--url``: one fixed base URL, no path selection."""
    if url:
        cfg.phone.url = url.strip().rstrip("/")
        cfg.phone.urls = []


def masked(cfg: Config) -> dict:
    d = dataclasses.asdict(cfg)
    d["path"] = str(cfg.path) if cfg.path else None
    for phone in [d["phone"], *d["phones"].values()]:
        if phone["token"]:
            phone["token"] = phone["token"][:4] + "…"
    if d["console"]["agent"]["token"]:
        d["console"]["agent"]["token"] = d["console"]["agent"]["token"][:4] + "…"
    return d
