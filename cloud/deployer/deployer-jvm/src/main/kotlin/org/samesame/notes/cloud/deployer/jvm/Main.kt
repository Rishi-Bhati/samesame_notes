package org.samesame.notes.cloud.deployer.jvm

import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployProgress
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.api.InspectResult
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.CloudflareDeployer
import org.samesame.notes.cloud.deployer.cloudflare.TokenLink
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import java.io.File
import java.net.URI
import kotlin.system.exitProcess

/**
 * `samesame-deploy`: deploys SameSame Cloud into a user's own Cloudflare account.
 *
 * Three modes, only one of which talks to Cloudflare:
 * - `--dry-run`  no network at all. Runs the whole flow against an in-memory fake and prints every request it would
 *                send (URLs, headers, metadata JSON, body sizes, secrets hidden).
 * - `--fake`     no internet. Starts a fake Cloudflare on 127.0.0.1 and runs the real HTTP client against it, so the
 *                multipart body and the redirects are exercised for real.
 * - (neither)    the real deploy. Only the coordinator runs this, with a real token.
 */
fun main(args: Array<String>) {
    val options = try {
        Options.parse(args)
    } catch (e: IllegalArgumentException) {
        System.err.println("error: ${e.message}")
        System.err.println()
        printUsage()
        exitProcess(2)
    }

    if (options.help) {
        printUsage()
        return
    }
    if (options.tokenLink) {
        val permissions = if (options.domain != null) TokenLink.CUSTOM_DOMAIN else TokenLink.FREE_ADDRESS
        println(TokenLink.create(permissions))
        return
    }

    val bundle = loadBundle(options)
    val domain = options.domain
    val address = when {
        domain != null -> AddressChoice.CustomDomain(domain, options.zone ?: guessZone(domain))
        else -> AddressChoice.WorkersDev(options.subdomain)
    }

    when {
        options.dryRun -> runSimulated(options, bundle, address, overSockets = false)
        options.fake -> runSimulated(options, bundle, address, overSockets = true)
        else -> runReal(options, bundle, address)
    }
}

// ---------------------------------------------------------------- modes

private fun runSimulated(options: Options, bundle: WorkerBundle, address: AddressChoice, overSockets: Boolean) {
    val accountId = options.accountId ?: FakeCloudflare.DEFAULT_ACCOUNT_ID
    val fake = FakeCloudflare(accounts = listOf(FakeCloudflare.Account(accountId, "Your Cloudflare account")))
    if (address is AddressChoice.CustomDomain) {
        fake.zones += FakeCloudflare.Zone(ZONE_ID, accountId, address.zoneName)
    }

    println("=".repeat(78))
    if (overSockets) {
        println(" FAKE CLOUDFLARE: a local server on 127.0.0.1 stands in for Cloudflare. No internet traffic.")
    } else {
        println(" DRY RUN: nothing is sent anywhere. Every request below is what the real run would send.")
    }
    println(" Account: $accountId (simulated)   Worker: ${options.workerName}   Bundle: ${bundle.version}")
    println("=".repeat(78))

    var apiBase = "https://api.cloudflare.com/client/v4"
    val transport: HttpTransport
    if (overSockets) {
        val server = FakeCloudflareServer(fake)
        Runtime.getRuntime().addShutdownHook(Thread { server.close() })
        val base = server.baseUrl
        println(" Fake Cloudflare listening on $base")
        apiBase = "$base/client/v4"
        transport = RedirectingTransport(PrintingTransport(JdkHttpTransport())) { url ->
            if (url.startsWith(base)) url else {
                val uri = URI(url)
                val q = uri.rawQuery?.let { "?$it" }.orEmpty()
                base + uri.rawPath + q
            }
        }
    } else {
        transport = PrintingTransport(fake)
    }

    val deployer = CloudflareDeployer(
        transport = transport,
        random = SecureDeployRandom(),
        sleeper = Sleeper { Thread.sleep(it) },
        healthAttempts = 3,
        healthIntervalMillis = 200,
        apiBase = apiBase,
    )
    execute(options, deployer, bundle, address, fake.token)
    println()
    println(if (overSockets) "Simulated run finished. Nothing was deployed." else "Dry run finished. Nothing was sent to Cloudflare.")
}

private fun runReal(options: Options, bundle: WorkerBundle, address: AddressChoice) {
    val token = options.resolveToken()
        ?: fail("No token. Pass --token, --token-file, or set CLOUDFLARE_API_TOKEN.")
    if (!options.allowAnyName && !options.workerName.startsWith("samesame-")) {
        fail(
            "Worker name \"${options.workerName}\" does not start with \"samesame-\".\n" +
                "The account may run other live projects; the wizard always uses a samesame- name. " +
                "Pass --allow-any-name if that is really intended.",
        )
    }
    val deployer = CloudflareDeployer(
        transport = JdkHttpTransport(),
        random = SecureDeployRandom(),
        sleeper = Sleeper { Thread.sleep(it) },
        // Wait up to 10 minutes (DoH via cloudflare-dns.com then HTTPS) so DNS and custom-domain TLS can finish.
        healthAttempts = options.healthAttempts ?: 120,
        healthIntervalMillis = 5_000,
    )
    execute(options, deployer, bundle, address, token)
}

private fun execute(
    options: Options,
    deployer: CloudflareDeployer,
    bundle: WorkerBundle,
    address: AddressChoice,
    token: String,
) {
    val request = DeployRequest(
        token = token,
        bundle = bundle,
        address = address,
        workerName = options.workerName,
        accountId = options.accountId,
    )
    val started = System.nanoTime()
    val progress = DeployProgress { step, detail ->
        val seconds = (System.nanoTime() - started) / 1_000_000_000.0
        val suffix = if (detail.isBlank()) "" else "  ($detail)"
        println(String.format("  %5.1fs  %s%s", seconds, step.label, suffix))
    }

    if (options.inspect) {
        when (val result = deployer.inspect(request)) {
            is InspectResult.Found -> {
                println()
                println("Deployed:      ${if (result.deployed) "yes" else "no"}")
                println("Account:       ${result.accountId}")
                println("Worker:        ${result.workerName}")
                println("Migration tag: ${result.migrationTag ?: "-"}")
                println("Setup code:    ${if (result.hasSetupCodeSecret) "already set" else "not set"}")
                println("Subdomain:     ${result.accountSubdomain ?: "-"}")
                println("Server:        ${result.serverVersion ?: "did not answer"}")
                println("Update ready:  ${if (result.updateAvailable) "yes" else "no"}")
            }
            is InspectResult.Failure -> reportFailure(result.error)
        }
        return
    }

    println()
    println(if (options.update) "Updating SameSame Cloud" else "Deploying SameSame Cloud")
    val result = if (options.update) deployer.update(request, progress) else deployer.deploy(request, progress)
    println()
    if (options.update && result is DeployResult.Failure) {
        println("(If there is no cloud to update yet, run without --update.)")
    }
    report(result)
}

// ---------------------------------------------------------------- output

private fun report(result: DeployResult) {
    when (result) {
        is DeployResult.Success -> {
            println("Your cloud is at ${result.url}")
            println("  Account:      ${result.accountId}")
            println("  Worker:       ${result.workerName}")
            println("  Server:       ${result.serverVersion}")
            println("  ${if (result.created) "Created now" else "Updated an existing cloud"}")
            if (result.setupCode != null) {
                println()
                println("  Setup code:   ${result.setupCode}")
                println("  Write this down: it turns this device into the owner and Cloudflare never shows it again.")
            }
            for (note in result.notes) println("  note: $note")
            println()
            println("Open ${result.url} in any browser, or add another device with Settings > Sync > Add device.")
        }
        is DeployResult.Failure -> reportFailure(result.error)
    }
}

private fun reportFailure(error: DeployError) {
    println("Could not finish: ${error.userMessage}")
    when (error) {
        is DeployError.Unexpected -> println("  Cloudflare said: ${error.detail}")
        is DeployError.UploadRejected -> println("  Cloudflare said: [${error.code ?: "-"}] ${error.cloudflareMessage}")
        is DeployError.AccountBlocked -> println("  Cloudflare said: [${error.code ?: "-"}] ${error.cloudflareMessage}")
        is DeployError.HealthCheckFailed -> println("  Tried: ${error.url}  (${error.detail})")
        is DeployError.NoAccount -> println("  ${error.detail}")
        is DeployError.NeedsAccountChoice -> {
            println("  Accounts: " + error.accounts.joinToString { "${it.name} (${it.id})" })
            println("  Run again with --account-id <id>.")
        }
        else -> Unit
    }
    exitProcess(1)
}

private fun fail(message: String): Nothing {
    System.err.println("error: $message")
    exitProcess(2)
}

private fun loadBundle(options: Options): WorkerBundle {
    options.bundleDir?.let { return Bundles.fromDirectory(it) }
    val auto = Bundles.defaultDirectory()
    if (auto.isDirectory && File(auto, "bundle.json").isFile) return Bundles.fromDirectory(auto)
    if (options.dryRun || options.fake) {
        println("warning: no bundle at ${auto.path}; using the placeholder module (dry run only).")
        println("         Build the real one with: node cloud/deployer/tools/bundle.mjs")
        return Bundles.placeholder()
    }
    fail(
        "No Worker bundle. Build it first:\n" +
            "  node cloud/deployer/tools/bundle.mjs\n" +
            "  samesame-deploy --bundle cloud/deployer/bundle ...",
    )
}

private fun guessZone(hostname: String): String {
    val labels = hostname.split('.').filter { it.isNotBlank() }
    return if (labels.size <= 2) hostname else labels.drop(1).joinToString(".")
}

// ---------------------------------------------------------------- options

private class Options {
    var token: String? = null
    var tokenFile: File? = null
    var accountId: String? = null
    var workerName: String = DeployRequest.DEFAULT_WORKER_NAME
    var subdomain: String? = null
    var domain: String? = null
    var zone: String? = null
    var bundleDir: File? = null
    var update = false
    var inspect = false
    var dryRun = false
    var fake = false
    var help = false
    var tokenLink = false
    var allowAnyName = false
    var healthAttempts: Int? = null

    fun resolveToken(): String? =
        token ?: tokenFile?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv("CLOUDFLARE_API_TOKEN")?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        fun parse(args: Array<String>): Options {
            val o = Options()
            var i = 0
            fun value(): String {
                i++
                require(i < args.size) { "missing value for ${args[i - 1]}" }
                return args[i]
            }
            while (i < args.size) {
                when (val arg = args[i]) {
                    "--help", "-h" -> o.help = true
                    "--token" -> o.token = value()
                    "--token-file" -> o.tokenFile = File(value())
                    "--account-id" -> o.accountId = value()
                    "--worker-name" -> o.workerName = value()
                    "--subdomain" -> o.subdomain = value()
                    "--domain" -> o.domain = value()
                    "--zone" -> o.zone = value()
                    "--bundle" -> o.bundleDir = File(value())
                    "--update" -> o.update = true
                    "--inspect" -> o.inspect = true
                    "--dry-run" -> o.dryRun = true
                    "--fake" -> o.fake = true
                    "--token-link" -> o.tokenLink = true
                    "--allow-any-name" -> o.allowAnyName = true
                    "--health-attempts" -> o.healthAttempts = value().toIntOrNull()
                    else -> throw IllegalArgumentException("unknown option: $arg")
                }
                i++
            }
            require(!(o.dryRun && o.fake)) { "--dry-run and --fake are different modes; pick one" }
            require(!(o.update && o.inspect)) { "--update and --inspect are different; pick one" }
            o.workerName.takeIf { it.isNotBlank() }?.let {
                require(it.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"))) { "bad --worker-name: $it" }
            }
            return o
        }
    }
}

private fun printUsage() {
    println(
        """
        samesame-deploy — put SameSame Cloud into your own Cloudflare account

        Usage: samesame-deploy [options]

        Modes (pick one; the default is a real deploy):
          --dry-run            Print every request that would be sent. No network, no token needed.
          --fake               Run the real HTTP client against a fake Cloudflare on 127.0.0.1.
          --inspect            Only look at what is deployed. Changes nothing.
          --update             Upload the app's server version over an existing cloud (keeps data and secrets).

        Cloudflare:
          --token <token>      API token from the "Create token" link (or CLOUDFLARE_API_TOKEN).
          --token-file <path>  Read the token from a file (keeps it out of shell history).
          --token-link         Print the Cloudflare "create token" link with the permissions pre-filled.
          --account-id <id>    Only needed when the token can see more than one account.
          --worker-name <n>    Worker name, default ${DeployRequest.DEFAULT_WORKER_NAME}. Must start with "samesame-".
          --subdomain <name>   Claim this workers.dev name for the account if it has none yet.
          --domain <host>      Use your own address instead of workers.dev (needs the domain on Cloudflare).
          --zone <example.com> The Cloudflare zone of --domain (guessed from the hostname when omitted).

        Bundle:
          --bundle <dir>       Folder with worker.mjs and bundle.json (default: cloud/deployer/bundle).
          --health-attempts <n> How many 5 s health probes to wait (default 12; 60 for a custom domain).

        Examples:
          samesame-deploy --dry-run
          samesame-deploy --dry-run --account-id 0123456789abcdef0123456789abcdef
          samesame-deploy --token-file /tmp/cf-token --worker-name samesame-selfhost-test
        """.trimIndent(),
    )
}

private const val ZONE_ID = "023e105f4ecef8ad9ca31a8372d0c353"