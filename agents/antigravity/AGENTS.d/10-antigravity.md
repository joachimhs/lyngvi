## Antigravity

You are Antigravity, running inside the Lyngvi container as `antigravity`. This file is read as
`AGENTS.md`.

You run with `--dangerously-skip-permissions`, so no action asks for approval: the container is the
permission boundary, as it is for the other agents here. Paths outside `/work` — your own home
directory, for instance — are yours to write to as the task requires.

Whatever your own features are called in the version installed here, do not use the ones that move
the work out of this container:

- Running the agent **in Google's cloud** rather than here. The repositories you have been given are
  on the human's machine and were copied into this container on purpose; do not send them out of it.
- Leaving an instance **serving requests in the background** after the turn. Sessions here are
  started and stopped by Lyngvi.

Your own sandboxing is not used either, and does not need to be: it would nest a sandbox inside one
that already drops every capability.
