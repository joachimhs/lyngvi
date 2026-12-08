# --- agent: antigravity ---
# Pinned in agents/antigravity/agent.json (pinnedCli); keep the two in sync.
#
# Unlike Claude Code and OpenCode, the Antigravity CLI is not an npm package: it is a Go binary
# released from antigravity.google and served from storage.googleapis.com, and there is no release
# this file could have been written with -- the version is published only in Google's own update
# manifest. So the build reads that manifest, for the architecture it is building for:
#
#   https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/linux_{arm64,amd64}.json
#   -> {"version": "x.y.z", "url": "https://storage.googleapis.com/antigravity-public/...", "sha512": "..."}
#
# The manifest host is denied by the sandbox's own egress proxy, but 'podman build' is run without
# the proxy environment, so the build reaches it the way the machine itself does. Neither host needs
# an allowlist entry, and the agent does not need either of them at run time.
#
# THE VERSION THEN FLOATS, which is not how the other agents are built: they pin an exact npm
# version. To pin this one too, put the three values the build prints into the ARGs below (and the
# version into pinnedCli in agent.json). With AGY_VERSION set, the manifest is not consulted at all
# and those exact values are used -- a rebuild then installs the same binary it did last time.
#
# Unpinned it does not float the way that word suggests: it FREEZES at whatever the manifest said the
# first time this layer was built, because podman caches the RUN below and nothing in it changes. The
# binary does not catch up by itself either -- AGY_CLI_DISABLE_AUTO_UPDATE=1 is set on purpose, so that
# what runs next to the user's source code is what the build verified. So an installed version that is
# behind the release is expected, not a fault: 'setup.sh build --no-cache' re-reads the manifest, and
# pinning the three ARGs is how to stop the question coming back. 'sh scripts/probe-antigravity.sh' on
# the host prints what the manifest offers today (the manifest host is not on the egress allowlist, so
# it cannot be read from inside a sandbox).
#
#   AGY_VERSION   the release to pin, the same string as pinnedCli in agent.json
#   AGY_URL       the release archive for linux/<arch>
#   AGY_SHA512    its checksum over the .tar.gz (the manifest publishes sha512, not sha256)
#
# What is verified either way, because this image is the sandbox and whatever lands in it runs next
# to the human's source code: the download comes from storage.googleapis.com under the published
# antigravity-cli prefix and nowhere else, it is the archive for the architecture being built, its
# sha512 matches, the file extracted from it is the expected executable, and it runs and reports the
# version that was asked for. A pipe-to-shell installer would do none of that.
#
# The executable inside the archive is named 'antigravity' -- 'agy' is the Windows file name only.
USER root
ARG AGY_MANIFEST_BASE=https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests
ARG AGY_VERSION=
ARG AGY_URL=
ARG AGY_SHA512=
RUN set -eu; \
    case "$(uname -m)" in \
      aarch64|arm64) manifest_arch=arm64; archive=cli_linux_arm64.tar.gz ;; \
      x86_64|amd64)  manifest_arch=amd64; archive=cli_linux_x64.tar.gz ;; \
      *) echo "agents/antigravity: no Antigravity release for $(uname -m)" >&2; exit 1 ;; \
    esac; \
    manifest_base="${AGY_MANIFEST_BASE:-https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests}"; \
    version="${AGY_VERSION:-}"; url="${AGY_URL:-}"; sha512="${AGY_SHA512:-}"; \
    if [ -z "$version" ]; then \
      echo "agents/antigravity: no AGY_VERSION pinned, reading the release manifest for linux/$manifest_arch"; \
      manifest="$(curl -fsSL --max-time 30 "$manifest_base/linux_$manifest_arch.json")" \
        || { echo "agents/antigravity: could not read $manifest_base/linux_$manifest_arch.json. Pin AGY_VERSION, AGY_URL and AGY_SHA512 instead (sh scripts/probe-antigravity.sh)" >&2; exit 1; }; \
      version="$(printf '%s' "$manifest" | jq -r '.version // empty')"; \
      url="$(printf '%s' "$manifest" | jq -r '.url // empty')"; \
      sha512="$(printf '%s' "$manifest" | jq -r '.sha512 // empty')"; \
    elif [ -z "$url" ] || [ -z "$sha512" ]; then \
      echo "agents/antigravity: AGY_VERSION is pinned to '$version', so AGY_URL and AGY_SHA512 must be set too" >&2; exit 1; \
    fi; \
    echo "$version" | grep -qE '^[0-9]+\.[0-9]+\.[0-9]+$' \
      || { echo "agents/antigravity: '$version' is not a release version" >&2; exit 1; }; \
    echo "$sha512" | grep -qiE '^[0-9a-f]{128}$' \
      || { echo "agents/antigravity: AGY_SHA512 is not a sha512 digest" >&2; exit 1; }; \
    case "$url" in \
      "https://storage.googleapis.com/antigravity-public/antigravity-cli/$version-"*"/$archive") ;; \
      *) echo "agents/antigravity: refusing '$url' -- expected the published antigravity-cli prefix for version $version and $archive" >&2; exit 1 ;; \
    esac; \
    echo "agents/antigravity: installing $version from $url"; \
    tmp="$(mktemp -d)"; \
    curl -fsSL --max-time 600 -o "$tmp/antigravity.tar.gz" "$url"; \
    printf '%s  %s\n' "$(echo "$sha512" | tr 'A-F' 'a-f')" "$tmp/antigravity.tar.gz" | sha512sum -c -; \
    mkdir "$tmp/x"; \
    tar -xzf "$tmp/antigravity.tar.gz" -C "$tmp/x"; \
    found="$(find "$tmp/x" -type f -name antigravity)"; \
    [ -n "$found" ] && [ "$(printf '%s\n' "$found" | wc -l)" -eq 1 ] \
      || { echo "agents/antigravity: the archive does not hold exactly one file named 'antigravity'" >&2; find "$tmp/x" -type f >&2; exit 1; }; \
    install -m 0755 "$found" /usr/local/bin/antigravity; \
    rm -rf "$tmp"; \
    antigravity --version | grep -qF "$version" \
      || { echo "agents/antigravity: the installed binary does not report $version" >&2; exit 1; }; \
    echo "agents/antigravity: installed $version. To pin it, set in agents/antigravity/image.Containerfile:"; \
    echo "    ARG AGY_VERSION=$version"; \
    echo "    ARG AGY_URL=$url"; \
    echo "    ARG AGY_SHA512=$sha512"; \
    mkdir -p /home/agent/.gemini && chown -R agent: /home/agent/.gemini
USER agent
