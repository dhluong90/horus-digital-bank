# Contributing

## Branches

`main` is always demoable. Never commit on `main`; work on a branch named for its type:

| Prefix | Use | Example |
|---|---|---|
| `feat/` | A new feature | `feat/payments/internal-transfer` |
| `fix/` | A bug fix | `fix/ledger/duplicate-hold` |
| `docs/` | Documentation only | `docs/roadmap-update` |
| `chore/` | Build, tooling, dependencies | `chore/compose-images` |

## Commits

Conventional Commits, with the service or area as the scope:

```
feat(payments): add internal transfer order
fix(ledger): release hold on rail reject
docs(roadmap): update POC day plan
```

## Pull requests

- One pull request per issue.
- Describe the change and show real command output as verification.
- Update the documentation in the same pull request as the code.
- Do not force-push.
