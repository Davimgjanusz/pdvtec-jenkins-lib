import br.com.pdvtec.PdvValidator

/**
 * Step `backupPdv`: gera o backup da instalacao do PDV no agente da loja.
 *
 * Executa o script local de backup (Bash no Linux, PowerShell no Windows) do
 * repositorio pdvtec-automacao-pdv, que precisa estar no workspace do agente.
 *
 * Decisoes de CPS e seguranca aplicadas aqui:
 *  - Nenhum objeto nao serializavel atravessa o step assincrono (`sh` /
 *    `powershell`): as variaveis locais sao apenas String e int.
 *  - A versao NAO e interpolada na linha de comando. Ela entra via `withEnv`
 *    como variavel de ambiente `PDV_TARGET_VERSION`, e o script a le de la.
 *    Assim, mesmo um valor malicioso seria tratado como dado, nunca como
 *    codigo. A validacao previa por PdvValidator e a segunda barreira.
 *  - Todo o trabalho real roda no agente; o Controller apenas orquestra.
 */
def call(Map config = [:]) {

    // --- Leitura e validacao dos parametros -------------------------------
    String versao = config.versao as String
    String sistema = PdvValidator.normalizarSistema((config.sistema ?: 'linux') as String)

    // Valida versao e sistema de uma vez, com mensagem acionavel.
    PdvValidator.validarConfiguracao([versao: versao, sistema: sistema])

    String scriptPath = (config.scriptPath ?: PdvValidator.caminhoPadrao('backup', sistema)) as String
    if (!PdvValidator.isCaminhoScriptValido(scriptPath)) {
        error "backupPdv: caminho de script invalido: '${scriptPath}'."
    }

    int timeoutSegundos = (config.timeoutSegundos ?: 120) as int

    echo "[backupPdv] Iniciando backup antes de aplicar a versao ${versao} (sistema=${sistema})."

    // --- Execucao no agente ------------------------------------------------
    timeout(time: timeoutSegundos, unit: 'SECONDS') {
        withEnv(["PDV_TARGET_VERSION=${versao}"]) {
            if (sistema == 'linux') {
                sh label: 'Backup do PDV (Linux)', script: """
                    set -eu
                    chmod +x '${scriptPath}'
                    './${scriptPath}' "\$PDV_TARGET_VERSION"
                """
            } else {
                powershell label: 'Backup do PDV (Windows)', script: """
                    \$ErrorActionPreference = 'Stop'
                    & './${scriptPath}' -Versao \$env:PDV_TARGET_VERSION
                """
            }
        }
    }

    echo "[backupPdv] Backup concluido."
}
