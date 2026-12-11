# AGENTS.md

Convenções deste repositório para qualquer agente ou pessoa que mexa no código.

## Commits

- Assunto curto em português, no estilo do histórico (`ci: ...`, `docs: ...`, `fix: ...`), com corpo explicando por que a mudança foi feita.
- Um assunto por commit.
- Sem travessão U+2014 nas mensagens nem nos documentos. Use vírgula, dois-pontos, parênteses ou hífen.

## Branch e PR

- A `main` tem proteção de branch: PR obrigatório, com os checks `build` e `Analyze (Java)` verdes antes do merge. Push direto na `main` é bloqueado, então toda mudança passa por branch, inclusive a leve.
- Nome da branch: `tipo/descricao-curta`, com tipo em `feat`, `fix`, `docs`, `ci`, `chore` ou `refactor`. Exemplo: `feat/revogacao-sessao`.
- Fluxo:

  ```
  git switch -c feat/minha-mudanca
  # trabalho...
  git push -u origin feat/minha-mudanca
  gh pr create --fill
  gh pr merge --merge --delete-branch
  ```

- Merge só com o CI verde. Apagar a branch depois do merge.

## Antes de abrir PR

- `mvn verify` passa (é o que o CI roda, com SpotBugs, JaCoCo e CodeQL).
- `git diff --check` sem saída, para não levar espaço sobrando.

## Push

- Sem `git push --force` em histórico já enviado e sem tentar furar a proteção da `main`.
