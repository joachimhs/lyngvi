#!/bin/sh
# Answers what agents/antigravity/agent.json and image.Containerfile could not be written with.
#
# Part 1 is no longer needed to build the image -- image.Containerfile reads the release manifest itself,
# and the build is not proxied, so it reaches the manifest the way the machine does. Run this when you
# want to *pin* the version instead of letting it float: it prints the three ARG values to paste in.
#
# Part 2 was the one thing no manifest can answer: where the ACP login puts the credential, which is
# what makes the GUI say "logged in" rather than "not logged in" forever. A real login has now answered
# it -- "antigravity-acp/antigravity-oauth-token", relative to the profile -- and agent.json says so.
# Run it again when the CLI version moves, to catch the day that path changes under us.
#
#   sh scripts/probe-antigravity.sh
#
# It only reads: nothing here changes the sandbox, and nothing is sent anywhere.
set -eu

manifest_base=https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests

case "$(uname -m)" in
    arm64|aarch64) arch=arm64 ;;
    *) arch=amd64 ;;
esac
case "$(uname -s)" in
    Darwin) os=darwin ;;
    *) os=linux ;;
esac

echo "=== 1. Pinning: AGY_VERSION, AGY_URL and AGY_SHA512 (image.Containerfile) + pinnedCli (agent.json) ==="
echo "Manifest: $manifest_base/${os}_${arch}.json"
echo "(the sandbox needs linux_${arch}.json -- pass OS=linux to override what this machine is)"
echo
if json=$(curl -fsS --max-time 20 "$manifest_base/${OS:-$os}_${arch}.json" 2>/dev/null); then
    printf '%s\n' "$json"
    echo
    echo "Paste into image.Containerfile as the three ARG defaults, and the version into"
    echo "agent.json as pinnedCli. The URL must stay under"
    echo "  https://storage.googleapis.com/antigravity-public/antigravity-cli/"
    echo "and the checksum is sha512 -- the build verifies both."
else
    echo "  Could not read the manifest. Inside a Lyngvi sandbox that is expected -- the host is not on"
    echo "  the egress allowlist. Run this part on the host machine. It does not block the image build:"
    echo "  'podman build' runs without the proxy environment and reads the manifest itself."
fi

echo
echo "=== 2. authFiles -- where the credential lands (needs the real CLI) ==="
agy=${AGY:-antigravity}
if ! command -v "$agy" >/dev/null; then
    echo "  No '$agy' on PATH, skipping. Set AGY=/path/to/antigravity once it is installed."
    echo "  (the executable is named 'antigravity'; 'agy.exe' is the Windows file name only)"
else
    "$agy" --version || echo "  (no --version; try '$agy version')"
    profile=${GEMINI_HOME:-$HOME/.gemini}
    echo "Logging in writes under the profile directory ($profile). After a successful"
    echo "  $agy acp --gemini-dir \"$profile\" --app-data-dir antigravity-acp --login"
    echo "these are the files that appeared:"
    find "$profile" -type f \( -name '*token*' -o -name '*cred*' -o -name '*auth*' \) 2>/dev/null \
        | sed "s|^$profile/|  |"
    echo "(the path relative to the profile goes in authFiles.subscription, with no leading '.gemini' --"
    echo " the state directory Lyngvi mounts there is the profile. Expected, from the login of 2026-11-24:"
    echo "   antigravity-acp/antigravity-oauth-token"
    echo " anything else means the CLI moved it, and the GUI goes back to saying 'not logged in')"
fi

echo
echo "=== 3. ask -- the open question, and the reason a turn still fails ==="
echo "The working third-party integration does not use print mode for work: it speaks Agent Client"
echo "Protocol over stdio, with"
echo "  antigravity acp --gemini-dir <dir> --app-data-dir antigravity-acp [--dangerously-skip-permissions]"
echo "Lyngvi has no ACP adapter, so agent.json asks for print mode instead."
echo "The prompt is the VALUE of -p, never stdin. Confirmed by the binary on 2026-11-28: with -p left"
echo "bare it exits 2 with 'Error: -p took \"--output-format\" as its prompt, so the intended prompt was"
echo "left as an argument and ignored. Attach the prompt to the flag (-p='your prompt')'. Note that the"
echo "same mistake is silent whenever the flag that follows -p is one the CLI does not need."
echo "Check whether print mode can stream at all:"
echo "  $agy --output-format stream-json -p='say ok and nothing else'"
echo "Expected for mapper=claude-stream-json: a first {\"type\":\"system\",\"subtype\":\"init\",…} line,"
echo "then {\"type\":\"assistant\",…} and a final {\"type\":\"result\",…}."
echo "Only '--output-format json' is confirmed to exist (that integration reads usage with"
echo "'-p /usage --output-format json --print-timeout 20s'). If stream-json is not a format, or if"
echo "there is no output without a TTY, then print mode is a dead end and the agent needs an ACP"
echo "adapter -- Lyngvi runs the agent with 'podman exec -i', without a TTY."

echo
echo "=== Safety check -- these must NOT be configured anywhere ==="
echo "Antigravity can run work outside this container; Lyngvi's templates never ask it to, but a"
echo "settings file left on the machine could."
for d in "${GEMINI_HOME:-$HOME/.gemini}" "$HOME/.antigravity" "$HOME/.config/antigravity"; do
    [ -d "$d" ] || continue
    grep -rlE 'remote[-_]?(agent|control)' "$d" 2>/dev/null | sed 's/^/  SEE /'
done
echo "(nothing listed is the expected result)"
