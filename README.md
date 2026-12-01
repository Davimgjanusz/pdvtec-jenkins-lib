# pdvtec-shared-library

Shared Library do Jenkins (*Pipeline: Shared Groovy Libraries*) da **PDVTEC**.
Concentra os steps de domínio usados pelos pipelines de atualização dos pontos
de venda, para que cada Jenkinsfile descreva **o quê** fazer, e não **como**.

## Objetivo na arquitetura da PDVTEC

A automação de PDV está dividida em dois repositórios com responsabilidades
distintas:

| Repositório | Papel |
| --- | --- |
| [`pdvtec-automacao-pdv`](https://github.com/Davimgjanusz/pdvtec-automacao-pdv) | Os scripts que rodam **dentro** do PDV (Bash e PowerShell) e o Jenkinsfile do rollout. É o que efetivamente toca a loja. |
| `pdvtec-shared-library` (este) | A cola entre o Jenkins e aqueles scripts: validação de entrada, timeouts, retentativas, rollback automático e documentação dos steps. |

A divisão existe por um motivo prático: os scripts precisam ser testáveis à mão
em um PDV, sem Jenkins no caminho. Esta biblioteca não reimplementa a lógica de
backup ou atualização — ela invoca os scripts no agente e cuida do que é
responsabilidade do orquestrador.

```
Jenkinsfile (pdvtec-automacao-pdv)
      |
      | @Library('pdvtec-shared-library@main')
      v
vars/executarOndaPdv  ->  backupPdv -> atualizarPdv -> healthcheckPdv
      |                                                      |
      |                                              (falhou) v
      |                                                  rollbackPdv
      v
  sh / powershell no agente da loja
      v
  scripts/linux/*.sh  ou  scripts/windows/*.ps1
```

## Estrutura

| Caminho | Conteúdo |
| --- | --- |
| `vars/` | Steps globais, um arquivo por step, em `camelCase`. Cada `<nome>.groovy` tem um `<nome>.txt` com a documentação. |
| `src/br/com/pdvtec/` | Classes auxiliares no layout de pacote Java. Hoje: `PdvValidator`. |
| `resources/br/com/pdvtec/config/` | Recursos estáticos. Hoje: `padroes-pdv.json`, que documenta os timeouts padrão — veja a nota abaixo. |
| `.github/workflows/` | `validar-library.yml` — valida steps, documentação, JSON, encoding e sintaxe Groovy. |

## Steps disponíveis

| Step | Função | Timeout padrão |
| --- | --- | --- |
| `backupPdv` | Gera o backup da instalação antes de atualizar. | 120 s |
| `atualizarPdv` | Aplica a versão do pacote no PDV. | 300 s |
| `healthcheckPdv` | Valida se o PDV voltou saudável, com retentativas. | 60 s por tentativa |
| `rollbackPdv` | Restaura o último backup. | 180 s |
| `executarOndaPdv` | Orquestra o ciclo completo com rollback automático. | — |

A documentação completa de cada um, com todos os parâmetros, fica visível no
próprio Jenkins em **Pipeline Syntax → Global Variable Reference**, renderizada
a partir dos arquivos `vars/*.txt`.

### Sobre `padroes-pdv.json`

Os timeouts padrão são **constantes no código** dos steps, sobrescrevíveis por
parâmetro no Jenkinsfile. O arquivo
`resources/br/com/pdvtec/config/padroes-pdv.json` é **especificação de
referência** e não é lido em tempo de execução.

A leitura via `libraryResource` + `readJSON` foi avaliada e descartada: traria
dependência do plugin *Pipeline Utility Steps* para obter quatro inteiros,
faria parsing na JVM do Controller e, em caso de falha de leitura, teria de
cair para esses mesmos valores — sem ganho de estabilidade.

Consequência prática: **ao alterar um timeout no código, atualize o JSON no
mesmo commit.** Nada quebra se eles divergirem, mas a referência passa a
mentir.

### Pré-requisito: checkout dos scripts no agente

Os steps executam `scripts/linux/*.sh` e `scripts/windows/*.ps1` **relativos ao
workspace do agente**. Esses scripts vêm do `pdvtec-automacao-pdv` e não fazem
parte desta biblioteca — o Jenkinsfile precisa fazer o checkout deles no agente
da loja antes de chamar qualquer step. É a causa mais comum de falha na
primeira execução em uma loja nova. Detalhes na seção do exemplo completo.

## Como cadastrar a biblioteca no Jenkins

Há dois lugares para registrar a biblioteca, e a diferença entre eles é de
**segurança**, não de conveniência.

### Global Trusted Pipeline Libraries (*trusted*)

**Manage Jenkins → System → Global Pipeline Libraries**

- O código roda **fora do Groovy Sandbox**, com acesso total à JVM do
  Controller: sistema de arquivos, credenciais, API interna do Jenkins.
- Nada precisa de aprovação em *In-process Script Approval*.
- Em troca, **quem tem commit nesta biblioteca tem controle do seu Jenkins**.
  Por isso a `main` deste repositório precisa de branch protection e revisão
  obrigatória.

É a opção adequada aqui, porque os steps usam `withEnv`, `timeout` e `retry` de
forma legítima, e a biblioteca é mantida pela própria equipe.

Configuração:

| Campo | Valor |
| --- | --- |
| Name | `pdvtec-shared-library` |
| Default version | `main` |
| Retrieval method | Modern SCM → Git |
| Project repository | `https://github.com/Davimgjanusz/pdvtec-shared-library.git` |
| Allow default version to be overridden | marcado (permite `@Library('...@develop')` em teste) |
| Include @Library changes in job recent changes | marcado |

> O campo **Name** é o identificador usado no `@Library(...)` e é tecnicamente
> independente do nome do repositório. Mesmo assim, aqui os dois são
> deliberadamente iguais — `pdvtec-shared-library` — para que ninguém precise
> lembrar de uma tradução entre eles ao ler um Jenkinsfile.

### Folder-level Shared Libraries (*untrusted* / sandbox)

**Folder → Configure → Pipeline Libraries**

- O código roda **dentro do Groovy Sandbox**, com as mesmas restrições de um
  Jenkinsfile comum.
- Qualquer chamada fora da allowlist exige aprovação manual em **Manage Jenkins
  → In-process Script Approval**, o que na prática trava o uso de métodos Java
  diretos.
- A vantagem é o isolamento: uma biblioteca de folder não compromete o
  Controller inteiro.

Use esta forma quando a biblioteca for mantida por um time que não deve ter
poder de administrador sobre o Jenkins.

## Como importar no Jenkinsfile

```groovy
@Library('pdvtec-shared-library@main') _
```

O `_` ao final não é enfeite: ele é o alvo da anotação, necessário quando não
se está importando uma classe específica. Variações úteis:

```groovy
// Fixa um commit ou tag, recomendado em produção para builds reproduzíveis
@Library('pdvtec-shared-library@v1.2.0') _

// Usa um branch de teste da biblioteca
@Library('pdvtec-shared-library@feat/novo-step') _

// Importa também uma classe de src/
@Library('pdvtec-shared-library@main')
import br.com.pdvtec.PdvValidator
```

## Exemplo completo: rollout em duas ondas

```groovy
@Library('pdvtec-shared-library@main') _

pipeline {
    agent none

    options {
        buildDiscarder(logRotator(numToKeepStr: '30', daysToKeepStr: '60'))
        disableConcurrentBuilds()
        timestamps()
    }

    parameters {
        string(name: 'VERSAO_PACOTE', defaultValue: '1.0.0',
               description: 'Versão do pacote a aplicar nas lojas')
        string(name: 'LABEL_PILOTO', defaultValue: 'loja-01',
               description: 'Label do agente da loja piloto')
        string(name: 'LABEL_PRODUCAO', defaultValue: 'pdv-producao',
               description: 'Label das lojas da onda principal')
    }

    stages {
        stage('Aprovar rollout') {
            steps {
                input(
                    message: "Aplicar a versão ${params.VERSAO_PACOTE} nas lojas?",
                    ok: 'Aprovar'
                )
            }
        }

        // Onda canário: uma loja valida a versão antes da liberação geral.
        stage('Onda 1 - Piloto') {
            agent { label "${params.LABEL_PILOTO}" }
            steps {
                checkout scm
                executarOndaPdv(versao: params.VERSAO_PACOTE)
            }
        }

        // Onda principal: só roda se o piloto passou.
        stage('Onda 2 - Produção') {
            agent { label "${params.LABEL_PRODUCAO}" }
            steps {
                checkout scm
                executarOndaPdv(
                    versao: params.VERSAO_PACOTE,
                    retentativas: 5,
                    intervaloSegundos: 10
                )
            }
        }
    }

    post {
        success {
            echo "Rollout da versão ${params.VERSAO_PACOTE} concluído."
        }
        failure {
            echo "Rollout da versão ${params.VERSAO_PACOTE} falhou. Verifique o rollback no log da onda."
        }
    }
}
```

Para uma loja Windows, basta `sistema: 'windows'`:

```groovy
executarOndaPdv(versao: params.VERSAO_PACOTE, sistema: 'windows')
```

### O `checkout` não é opcional

O `checkout scm` nos dois estágios acima é **obrigatório**. Os steps executam
`scripts/linux/*.sh` e `scripts/windows/*.ps1` **relativos ao workspace do
agente**, e esses scripts vêm do `pdvtec-automacao-pdv` — não desta
biblioteca. Importar a biblioteca com `@Library` disponibiliza os *steps*, não
os scripts.

Sem o checkout, o step falha com algo como
`./scripts/linux/backup-pdv.sh: No such file or directory`.

O `checkout scm` funciona quando o Jenkinsfile está no próprio
`pdvtec-automacao-pdv`. Se ele morar em outro repositório, faça o checkout
explícito:

```groovy
stage('Onda 1 - Piloto') {
    agent { label "${params.LABEL_PILOTO}" }
    steps {
        checkout([
            $class: 'GitSCM',
            branches: [[name: '*/main']],
            userRemoteConfigs: [[
                url: 'https://github.com/Davimgjanusz/pdvtec-automacao-pdv.git',
                credentialsId: 'github-pdvtec'
            ]]
        ])
        executarOndaPdv(versao: params.VERSAO_PACOTE)
    }
}
```

Note que o checkout precisa acontecer **dentro** do estágio que declara o
`agent` da loja. Um checkout feito em outro agente não coloca arquivo nenhum no
workspace do PDV.

## Regras de desenvolvimento

### 1. Conformidade com CPS

Todo Groovy em `vars/` e `src/` passa pela transformação CPS
(*Continuation-Passing Style*), que permite ao Jenkins suspender um build e
retomá-lo depois de um reinício do Controller. Isso impõe uma regra concreta:

**Nenhum objeto não serializável pode estar vivo em uma variável local que
atravesse um step assíncrono** (`sh`, `bat`, `powershell`, `sleep`, `input`,
`timeout`, `checkout`).

Os casos que mais aparecem:

| Objeto | Por que quebra |
| --- | --- |
| `java.util.regex.Matcher` | Produzido por `=~`. Não é serializável. |
| `JsonSlurper`, `XmlSlurper` | Parsers com estado interno não serializável. |
| Iteradores, `Stream` | Guardam posição e referência à coleção original. |
| Conexões (socket, JDBC, HTTP) | Recurso do sistema operacional, impossível de persistir. |

O sintoma é um build que falha com
`java.io.NotSerializableException: java.util.regex.Matcher` — frequentemente
muito depois da linha culpada, o que torna o diagnóstico caro. É mais barato
seguir a regra.

### 2. `@NonCPS` para lógica auxiliar pura

Um método que faz apenas computação Groovy e **não chama nenhum step do
Jenkins** deve ser anotado com `@NonCPS`. Ele então executa de uma vez, sem
transformação CPS, e pode usar `Matcher`, closures de coleção e afins
livremente — desde que nada disso **escape** do método.

```groovy
import com.cloudbees.groovy.cps.NonCPS

@NonCPS
static boolean isVersaoValida(String versao) {
    return versao ==~ /^[a-zA-Z0-9._-]+$/   // devolve boolean, não o Matcher
}
```

Dois limites importantes: um método `@NonCPS` **não pode chamar steps** (`sh`,
`echo`), e não pode ser suspenso — logo, nada de `sleep` dentro dele.

### 3. Controller leve: Groovy é só cola

Não faça processamento pesado, parsing de arquivo grande (`readFile` +
`JsonSlurper`) nem requisição HTTP na JVM do Controller. Ele é compartilhado por
todos os jobs da organização: o que você consome ali, consome de todos.

O trabalho real vai para o agente, via `sh` ou `powershell`. Esta biblioteca
não lê nenhum arquivo em tempo de execução: os valores padrão são constantes em
código, e por isso ela também não depende de nenhum plugin além do Pipeline
básico.

### 4. Nunca sobrescrever steps nativos

Um arquivo `vars/sh.groovy` substitui o step `sh` em **todos** os pipelines que
importam a biblioteca. Nomes proibidos incluem `sh`, `bat`, `powershell`,
`echo`, `timeout`, `input`, `node`, `stage`, `script`, `retry`, `sleep`,
`error`, `dir`, `withEnv`, `checkout`, `build`.

Use nomes de domínio em `camelCase`: `backupPdv`, `atualizarPdv`,
`healthcheckPdv`, `rollbackPdv`, `executarOndaPdv`. O workflow de CI falha o PR
automaticamente se um nome proibido aparecer.

### 5. Um `.txt` para cada step

Para cada `vars/<nome>.groovy`, é **obrigatório** um `vars/<nome>.txt`. O
Jenkins renderiza esse arquivo na página *Global Variable Reference*, e é ali
que quem escreve Jenkinsfile descobre os parâmetros do step. Aceita HTML
simples (`<h2>`, `<p>`, `<pre>`, `<table>`, `<ul>`).

O CI valida os pares nas duas direções: step sem documentação e documentação
órfã ambos falham o PR.

### 6. Validar entrada antes de chegar ao shell

Todo valor que vem de parâmetro de build passa por `PdvValidator` antes de
qualquer `sh`/`powershell`. E a passagem para o script é feita por **variável
de ambiente**, nunca por interpolação na linha de comando:

```groovy
// Correto: o valor é dado, não código
withEnv(["PDV_TARGET_VERSION=${versao}"]) {
    sh './scripts/linux/atualizar-pdv.sh "$PDV_TARGET_VERSION"'
}

// Errado: versao = '1.0.0; rm -rf /' vira comando
sh "./scripts/linux/atualizar-pdv.sh ${versao}"
```

### 7. Encoding e quebras de linha

Todos os arquivos em **UTF-8 sem BOM** com final de linha **LF**, garantido pelo
[.gitattributes](.gitattributes) e verificado no CI. O Controller interpreta os
`.groovy` direto do checkout: um BOM ou CRLF pode quebrar o parser Groovy e a
renderização dos `.txt`.

## Fluxo de contribuição

1. Branch a partir de `main`, com prefixo `feat/...` ou `fix/...`.
2. Se mexeu em `vars/`, atualize o `.txt` correspondente no mesmo commit.
3. Abra PR para `main`; o workflow `Validacao da Shared Library` precisa passar.
4. Teste em um pipeline real apontando para o seu branch
   (`@Library('pdvtec-shared-library@feat/seu-branch') _`) antes de pedir
   revisão.
5. Para produção, crie uma tag (`v1.2.0`) e prefira referenciá-la no
   Jenkinsfile, em vez de `@main` — builds passados ficam reproduzíveis.

Como esta biblioteca é *trusted* e roda fora do sandbox, a `main` precisa de
branch protection com revisão obrigatória: um commit aqui tem o mesmo alcance
que uma alteração na configuração do Jenkins.
