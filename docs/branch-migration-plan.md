# Branch migration and cleanup plan
Snapshot refreshed after the NeoForge-only migration review. Counts are `ahead/behind` in two independent comparisons:
- **fork列**: `origin/<branch>` relative to `origin/mc/1.21.1-remote`
- **upstream列**: `origin/<branch>` relative to the same-name branch fetched read-only from `indemnity83/logistics` as `upstream/<branch>`
A `0/0` upstream comparison means the fork branch is byte-for-byte the same branch tip as upstream. Such branches are inherited upstream state, not fork-specific work. No branch was renamed or deleted.
## Branch-by-branch comparison
| Branch | fork ahead/behind | upstream ahead/behind | Classification |
|---|---:|---:|---|
| `arboretum-basic-viability` | 841/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `archive/remote-gateway-v1-before-v2` | 0/66 | counterpartなし | fork独自だが active line に merge済み。削除候補（archive判断後） |
| `cable-tiers` | 749/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/1.21.1/actions/setup-java-6.1.0` | 1/170 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/1.21.1/amannn/action-semantic-pull-request-6.1.2` | 1/158 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/1.21.1/amannn/action-semantic-pull-request-6.1.3` | 1/116 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/1.21.1/getsentry/action-release-3.9.1` | 1/116 | counterpartなし | fork側に残る生成branch。upstream counterpartなし。生成元自動化廃止に伴い削除候補 |
| `dependabot/github_actions/mc/1.21.11/Kir-Antipov/mc-publish-3.3.2` | 823/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/1.21.11/anthropics/claude-code-action-1.0.286` | 873/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/amannn/action-semantic-pull-request-6.1.3` | 880/1025 | counterpartなし | fork側に残る生成branch。upstream counterpartなし。生成元自動化廃止に伴い削除候補 |
| `dependabot/github_actions/mc/26.1/anthropics/claude-code-action-1.0.266` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/anthropics/claude-code-action-1.0.269` | 840/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/anthropics/claude-code-action-1.0.286` | 880/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/getsentry/action-release-3.8.0` | 853/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/getsentry/action-release-3.9.1` | 880/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.1/gradle/actions/setup-gradle-6.4.1` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/actions/setup-java-6.2.0` | 842/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/actions/setup-java-6.3.0` | 855/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/amannn/action-semantic-pull-request-6.1.2` | 842/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/anthropics/claude-code-action-1.0.266` | 838/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/anthropics/claude-code-action-1.0.286` | 882/1025 | 1/8 | 生成Dependabot branch。upstream差分ありだが自動生成更新のため個別価値はPR確認で判断 |
| `dependabot/github_actions/mc/26.2/getsentry/action-release-3.7.2` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.2/getsentry/action-release-3.9.1` | 882/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/github_actions/mc/26.3/anthropics/claude-code-action-1.0.266` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.1/com.diffplug.spotless-8.11.0` | 1/153 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.1/io.sentry-sentry-8.62.0` | 1/164 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.1/io.sentry-sentry-8.63.0` | 1/158 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.1/io.sentry-sentry-8.64.0` | 1/145 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.11/com.diffplug.spotless-8.11.0` | 833/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.11/com.diffplug.spotless-8.12.0` | 873/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.11/gradle-wrapper-9.9.1` | 845/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.11/io.sentry-sentry-8.63.0` | 831/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/1.21.11/io.sentry.jvm.gradle-6.27.0` | 845/1014 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.1/com.diffplug.spotless-8.12.0` | 880/1025 | counterpartなし | fork側に残る生成branch。upstream counterpartなし。生成元自動化廃止に伴い削除候補 |
| `dependabot/gradle/mc/26.1/gradle-wrapper-9.9.0` | 840/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.1/io.sentry-sentry-8.63.0` | 840/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.1/io.sentry.jvm.gradle-6.24.0` | 828/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.1/io.sentry.jvm.gradle-6.25.0` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.1/io.sentry.jvm.gradle-6.26.0` | 845/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.2/com.diffplug.spotless-8.11.0` | 842/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.2/io.sentry-sentry-8.62.0` | 838/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.2/io.sentry-sentry-8.63.0` | 842/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.2/io.sentry-sentry-8.65.0` | 882/1025 | counterpartなし | fork側に残る生成branch。upstream counterpartなし。生成元自動化廃止に伴い削除候補 |
| `dependabot/gradle/mc/26.2/io.sentry.jvm.gradle-6.25.0` | 838/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.2/io.sentry.jvm.gradle-6.26.0` | 848/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.3/com.diffplug.spotless-8.11.0` | 846/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.3/com.diffplug.spotless-8.12.0` | 880/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.3/gradle-wrapper-9.9.2` | 880/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `dependabot/gradle/mc/26.3/io.sentry-sentry-8.65.0` | 880/1025 | counterpartなし | fork側に残る生成branch。upstream counterpartなし。生成元自動化廃止に伴い削除候補 |
| `dependabot/gradle/mc/26.3/io.sentry.jvm.gradle-6.24.0` | 827/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `devin/1765116000-fixed-speed-transport` | 0/1 | counterpartなし | fork独自だが active line に merge済み。削除候補（archive判断後） |
| `devin/1796549752-prevent-supplier-self-providers` | 888/1025 | counterpartなし | fork独自の未mergeコミットを持つ。削除不可・移行/PRレビュー必要 |
| `docs` | 211/1107 | 0/6 | 上流継承のみ（upstreamより古い）。fork独自コミットなし |
| `external-basic-pipe-input` | 7/111 | counterpartなし | fork独自の未mergeコミットを持つ。削除不可・移行/PRレビュー必要 |
| `farm-body-concepts` | 834/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-courtyard-tiers` | 817/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-soil-at-farm-level` | 815/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-survey-preview` | 832/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-tier-hud` | 822/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-tiers-docs` | 816/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farm-work-budget` | 818/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `farming-upgrade-kits` | 854/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `feat/remote-gateway` | 0/26 | counterpartなし | fork独自だが active line に merge済み。削除候補（archive判断後） |
| `fix-provider-reservation-extraction` | 892/1025 | counterpartなし | fork独自の未mergeコミットを持つ。削除不可・移行/PRレビュー必要 |
| `machine-tier-contract` | 816/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `machine-upgrade-kits` | 821/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `machine-upgrade-slot` | 796/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |
| `mc/1.21.1` | 8/111 | 8/17 | upstream counterpartあり + fork独自コミットあり。削除不可・個別移行レビュー必要 |
| `mc/1.21.1-remote` | 0/0 | counterpartなし | 現在のfork active development line。保持し、将来の `main` 作成元とする |
| `mc/1.21.11` | 882/1014 | 4/16 | upstream counterpartあり + fork独自コミットあり。削除不可・個別移行レビュー必要 |
| `mc/26.1` | 887/1025 | 4/18 | upstream counterpartあり + fork独自コミットあり。削除不可・個別移行レビュー必要 |
| `mc/26.2` | 889/1025 | 4/18 | upstream counterpartあり + fork独自コミットあり。削除不可・個別移行レビュー必要 |
| `mc/26.3` | 893/1025 | 9/17 | upstream counterpartあり + fork独自コミットあり。削除不可・個別移行レビュー必要 |
| `release-please--branches--mc/1.21.1--components--mc1.21.1` | 1/117 | 1/18 | 生成Release Please branch。upstream差分あり。廃止済み自動化のため通常は不要 |
| `release-please--branches--mc/1.21.11--components--mc1.21.11` | 872/1014 | 1/21 | 生成Release Please branch。upstream差分あり。廃止済み自動化のため通常は不要 |
| `release-please--branches--mc/26.1--components--mc26.1` | 879/1025 | 1/21 | 生成Release Please branch。upstream差分あり。廃止済み自動化のため通常は不要 |
| `release-please--branches--mc/26.2--components--mc26.2` | 881/1025 | 1/21 | 生成Release Please branch。upstream差分あり。廃止済み自動化のため通常は不要 |
| `release-please--branches--mc/26.3--components--mc26.3` | 879/1025 | 1/21 | 生成Release Please branch。upstream差分あり。廃止済み自動化のため通常は不要 |
| `remote-gateway-research` | 0/109 | counterpartなし | fork独自だが active line に merge済み。削除候補（archive判断後） |
| `requester-gui-modernization-1.21.1` | 0/10 | counterpartなし | fork独自だが active line に merge済み。削除候補（archive判断後） |
| `tiered-batteries` | 750/1025 | 0/0 | 上流継承のみ（同一SHA）。fork copyを失っても upstream に同一内容が残る |

## Interpretation
### Purely inherited upstream branches
Branches whose upstream comparison is `0/0` have no fork-only commits at their tips. This includes the farm/machine/tier experiment branches (`arboretum-basic-viability`, `cable-tiers`, `farm-*`, `machine-*`, `tiered-batteries`), most Dependabot branches, and several upstream `release-please--*` branches. They are deletion candidates in this fork only because the same refs remain upstream; deletion is still prohibited in this PR.
`docs` is `0/6` against upstream: it has no fork-only commit and is simply behind upstream. It is also inherited upstream state rather than independent fork work.
### Upstream branches with fork-added commits
The version-line copies diverge from upstream and must not be treated as inherited-only:

- `mc/1.21.1`: 8 fork-side commits, including external Basic Pipe input and supplier dispatch fixes.
- `mc/1.21.11`, `mc/26.1`, `mc/26.2`: 4 fork-side supplier dispatch fix commits each.
- `mc/26.3`: 9 fork-side commits, including supplier fixes plus provider reservation/final reservation fixes.
- `release-please--*`: generally one generated release commit ahead of upstream; because Release Please is removed, they are deletion candidates only after confirming no release note content needs preservation.
- One Dependabot branch (`dependabot/github_actions/mc/26.2/anthropics/claude-code-action-1.0.286`) is `1/8` against upstream; this is generated dependency churn, not feature work, but its PR state should be checked before deletion.
### Fork-only branches
Branches without upstream counterparts and with `0` ahead of the active line are already merged or fully contained: `archive/remote-gateway-v1-before-v2`, `devin/1765116000-fixed-speed-transport`, `feat/remote-gateway`, `remote-gateway-research`, and `requester-gui-modernization-1.21.1`. They are deletion candidates only after archive/tag decisions.

Branches without upstream counterparts and with unmerged commits require explicit migration or patch-equivalence review: `external-basic-pipe-input`, `devin/1796549752-prevent-supplier-self-providers`, and `fix-provider-reservation-extraction`. Their commits must not be discarded based only on divergence counts.
## Migration to `main`
Recommended sequence after this PR is merged and CI is green:

1. Freeze feature merges to `mc/1.21.1-remote` briefly.
2. Create `main` from the exact current head of `mc/1.21.1-remote`.
3. Change the GitHub default branch to `main`.
4. Retarget open fork PRs from `mc/1.21.1-remote` to `main`.
5. Update branch protection/rulesets for `main` and required check names.
6. Update `.github/dependabot.yml` `target-branch` from `mc/1.21.1-remote` to `main`.
7. Keep `mc/1.21.1-remote` read-only for a short transition period, then archive or delete it only after all open PRs and automation are retargeted.
8. Do not reuse upstream-style `mc/1.21.1` as the default branch; this fork has exactly one active Minecraft line.
## Prohibited in the current migration PR
The following remain maintainer-only and were not performed: default branch changes, branch renames, remote branch deletion, force-push, protection/ruleset changes, formal release publication, upstream-repository changes, and automatic merges.
