# LichessPuzzlePuller

Java 25 / Maven tool that builds the static Lichess puzzle repository for the VRChat chess prefab
[UdonChessBoard](https://github.com/WesternIcelander/UdonChessBoard).
The design, decisions, and implementation checklist are in `PLAN.md`. Read it before working.

## Layout

- Project root: the tool's source, branch `main`.
- `plan/`: a git worktree of this same repo on branch `plan`. It holds `PLAN.md` and this file.
  The root's `PLAN.md` and `CLAUDE.md` are symlinks into it.
- `repository/`: a **separate** git repo (`WesternIcelander/ChessPuzzles`, served by GitHub Pages).
  It's the tool's output, not part of this repo.
  - **Never commit to `repository/` directly** (no `git commit`, `git add`, merges, etc. by hand).
    Only the tool commits there, when it runs during testing.
  - To undo test runs, **resetting is allowed**: `git -C repository reset --hard <commit>`
    to an earlier state. Never reset to before a commit that has already been pushed to `origin`,
    because the tool never force-pushes, so its next push would be rejected.
  - Pushing (by the tool, without `--no-push`) needs the user's go-ahead (§9 step B1).

## Implementation workflow

Work through `PLAN.md` §9 one step at a time, in order. After each step is done:

1. **Commit the code on `main`** from the project root. Commit only that step's changes, and confirm
   `mvn -q package` and the tests pass first.
2. **Update the plan on `plan`**, in `plan/`:
   - Tick the step: `- [ ]` → `- [x]`.
   - Add notes under the step with the `main` commit's 7-character hash
     (`git rev-parse --short=7 main`). For example:
     `      - Done in \`a1b2c3d\`: what was built, deviations from the plan, follow-ups.`
   - Update any other section of the plan the step changed (decisions, defaults, numbers).
3. **Commit on `plan`**, from inside `plan/`.
4. **Push both branches, `main` first, then `plan`:** `git push origin main && git push origin plan`.

The hash in the notes always refers to the `main` commit from step 1, so commit `main` first.
