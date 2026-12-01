import br.com.pdvtec.PdvValidator

/**
 * Step `healthcheckPdv`: valida se o PDV voltou saudavel apos uma atualizacao
 * ou um rollback.
 *
 * O servico do PDV pode levar alguns segundos para subir depois do restart,
 * entao o step tolera falhas transitorias: tenta ate `retentativas` vezes,
 * aguardando `intervaloSegundos` entre as tentativas.
 *
 * Decisoes de CPS aplicadas aqui:
 *  - O contador de tentativas e um `int`, serializavel, e por isso pode
 *    atravessar com seguranca os steps assincronos `sleep` e `sh`.
 *  - O `sleep` acontece ANTES de cada nova tentativa, nunca depois da ultima.
 *    Alem de nao desperdicar tempo em um build que ja vai falhar, esse
 *    desenho evita manter o objeto de excecao vivo atravessando o `sleep`.
 *  - Nenhum `Matcher` ou parser e criado aqui; a validacao fica em
 *    PdvValidator, cujos metodos sao @NonCPS.
 */
def call(Map config = [:]) {

    // --- Leitura e validacao dos parametros -------------------------------
    // Este step nao recebe `versao`: ele apenas verifica o estado corrente do
    // PDV, qualquer que seja a versao instalada.
    String sistema = PdvValidator.normalizarSistema((config.sistema ?: 'linux') as String)

    String scriptPath = (config.scriptPath ?: PdvValidator.caminhoPadrao('healthcheck', sistema)) as String
    if (!PdvValidator.isCaminhoScriptValido(scriptPath)) {
        error "healthcheckPdv: caminho de script invalido: '${scriptPath}'."
    }

    int timeoutSegundos = (config.timeoutSegundos ?: 60) as int
    int retentativas = (config.retentativas ?: 3) as int
    int intervaloSegundos = (config.intervaloSegundos ?: 5) as int

    if (retentativas < 1) {
        error "healthcheckPdv: 'retentativas' deve ser no minimo 1 (recebido: ${retentativas})."
    }
    if (intervaloSegundos < 0) {
        error "healthcheckPdv: 'intervaloSegundos' nao pode ser negativo (recebido: ${intervaloSegundos})."
    }

    echo "[healthcheckPdv] Validando o PDV (sistema=${sistema}, ate ${retentativas} tentativa(s), " +
         "intervalo=${intervaloSegundos}s)."

    // --- Execucao no agente, com retentativas ------------------------------
    int tentativa = 0

    retry(retentativas) {
        tentativa++

        // Aguarda apenas entre tentativas: o servico do PDV pode ainda estar
        // subindo. Na primeira passagem nao ha motivo para esperar.
        if (tentativa > 1) {
            echo "[healthcheckPdv] Tentativa ${tentativa}/${retentativas}; " +
                 "aguardando ${intervaloSegundos}s antes de verificar novamente."
            sleep(time: intervaloSegundos, unit: 'SECONDS')
        }

        timeout(time: timeoutSegundos, unit: 'SECONDS') {
            if (sistema == 'linux') {
                sh label: "Healthcheck do PDV (Linux) - tentativa ${tentativa}", script: """
                    set -eu
                    chmod +x '${scriptPath}'
                    './${scriptPath}'
                """
            } else {
                powershell label: "Healthcheck do PDV (Windows) - tentativa ${tentativa}", script: """
                    \$ErrorActionPreference = 'Stop'
                    & './${scriptPath}'
                """
            }
        }
    }

    echo "[healthcheckPdv] PDV saudavel (aprovado na tentativa ${tentativa})."
}
