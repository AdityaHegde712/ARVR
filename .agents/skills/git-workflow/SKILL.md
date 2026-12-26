---
name: git-workflow
description: Project-specific Full Mode Git workflow for ARVR. Central branch is main; feature branches are created from main, rebased onto origin/main, and merged exclusively via PRs into main. Enforces conventional commits and prohibits agent merges.
---

# ARVR Git Workflow (Full Mode — `main`-Central Variant)

## 1. Branch Architecture
This repository uses a two-tier `main`-central workflow (no `dev` branch):
- `main`: Central canonical and integration branch.
- Feature branches: Short-lived branches created off `main` using standard conventional prefixes (e.g., `feat/<feature-name>`, `fix/<bug-name>`, `refactor/<area>`, `docs/<topic>`).

**Invariants**:
- Do not commit code changes directly to `main` (exception: explicit owner-approved baseline or docs-only commits).
- All feature branches must branch off `main`.
- **Branch naming rule**: Always use standard conventional prefixes (`feat/`, `fix/`, `refactor/`, `test/`, `docs/`, `chore/`). **Never use `track/`** as a branch prefix.
- All rebases must target `origin/main`.
- All pull requests must target `main`.
- Agents must never merge branches locally or remotely. Humans review and merge PRs on GitHub.

---

## 2. Documentation-Only Fast-Track to `main`
If changes consist **exclusively** of documentation (`*.md`, `docs/*`, `.agent-tasks/*` markdown, `README*`), they may be committed and pushed directly to `main` when requested by the owner:
1. Verify `git status` shows only documentation files.
2. Sync `main`: `git checkout main` then `git pull origin main`.
3. Stage and commit with `docs:` prefix.
4. Push: `git push origin main`.
5. Rebase active feature branches onto `origin/main`.

---

## 3. Feature Initialization
1. `git fetch origin`
2. `git checkout main`
3. `git pull origin main`
4. `git checkout -b feat/<feature-name> main` (use standard conventional prefixes like `feat/`, `fix/`, `refactor/`, `docs/` — never `track/`)

---

## 4. Rebasing onto `origin/main`
When resuming work or reconciling upstream changes:
1. `git fetch origin`
2. `git rebase origin/main`
3. Resolve conflicts cleanly, run `./gradlew.bat :app:testDebugUnitTest --no-daemon`, then `git rebase --continue`.

---

## 5. Pull Request Rules & Template
PRs always target **`main`**. Draft PRs using:
- **Title**: `<type>(<scope>): <short description>`
- **Body**:
  ```markdown
  ## Summary of Changes
  - <Concrete change>

  ## Target Branch
  - `main`

  ## Track / Owner
  - Track A (`ar/`) or Track B (`model/`, `ui/`)

  ## Files Touched
  - `<path/to/file>`: <brief description>

  ## Verification & Testing Evidence
  - [x] Unit tests pass: `.\gradlew.bat :app:testDebugUnitTest --no-daemon`
  - [x] Build passes: `.\gradlew.bat :app:assembleDebug --no-daemon`
  - [ ] On-device smoke check performed: `<observation>`
  ```

---

## 6. Post-Merge Reconciliation
After a PR is merged on GitHub:
1. `git fetch --prune origin`
2. `git checkout main`
3. `git pull origin main`
4. `git branch -d <merged-branch>`

---

## 7. Conventional Commit Prefixes
Allowed prefixes: `feat:`, `fix:`, `test:`, `refactor:`, `docs:`, `chore:`, `build:`, `ci:`, `perf:`, `style:`.
Avoid vague messages (`wip`, `update stuff`, `changes`). Verify exit codes and output before reporting any Git operation as succeeded.

---

## 8. Completion Checklist
- [ ] Active branch inspected (`git status`, `git branch`).
- [ ] Code changes on a feature branch off `main` (unless owner-approved baseline/docs-only).
- [ ] Rebased onto `origin/main` only.
- [ ] Tests and build verified before committing.
- [ ] Conventional commit header used.
- [ ] No local or remote merge executed by the agent.
- [ ] PR draft targets `main`.
