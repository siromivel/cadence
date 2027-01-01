package cadence

import cadence.db.Store
import cadence.db.configureJdbi
import cadence.web.BrowserGuard
import cadence.web.CadenceResource
import cadence.web.UserErrorMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.dropwizard.assets.AssetsBundle
import io.dropwizard.configuration.EnvironmentVariableSubstitutor
import io.dropwizard.configuration.SubstitutingSourceProvider
import io.dropwizard.core.Application
import io.dropwizard.core.Configuration
import io.dropwizard.core.setup.Bootstrap
import io.dropwizard.core.setup.Environment
import io.dropwizard.db.DataSourceFactory
import io.dropwizard.jdbi3.JdbiFactory
import java.time.Clock
import org.flywaydb.core.Flyway

class CadenceConfiguration : Configuration() {
    var database: DataSourceFactory = DataSourceFactory()
    /** Comma-separated. */
    var allowedHosts: String = "localhost,127.0.0.1"
}

open class CadenceApplication(private val clock: Clock = Clock.systemUTC()) :
    Application<CadenceConfiguration>() {
    override fun getName(): String = "cadence"

    override fun initialize(bootstrap: Bootstrap<CadenceConfiguration>) {
        bootstrap.configurationSourceProvider =
            SubstitutingSourceProvider(
                bootstrap.configurationSourceProvider,
                EnvironmentVariableSubstitutor(false),
            )
        bootstrap.objectMapper.registerKotlinModule()
        bootstrap.addBundle(AssetsBundle("/assets", "/assets", null))
    }

    override fun run(configuration: CadenceConfiguration, environment: Environment) {
        val database = configuration.database
        // Postgres puts the offending values in an error's detail; keep them out of the log.
        database.properties["logServerErrorDetail"] = "false"
        Flyway.configure()
            .dataSource(database.url, database.user, database.password)
            .load()
            .migrate()
        val jdbi = configureJdbi(JdbiFactory().build(environment, database, "postgresql"))
        environment.jersey().apply {
            register(BrowserGuard(configuration.allowedHosts.split(",").map { it.trim() }.toSet()))
            register(UserErrorMapper())
            register(CadenceResource(Store(jdbi), clock))
        }
    }
}

fun main(args: Array<String>) {
    CadenceApplication().run(*args)
}
