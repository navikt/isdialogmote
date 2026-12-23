package no.nav.syfo.infrastructure.client.cache

import no.nav.syfo.api.authentication.configuredJacksonMapper
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import redis.clients.jedis.RedisClient
import redis.clients.jedis.exceptions.JedisConnectionException
import redis.clients.jedis.params.SetParams

class ValkeyStore(private val redisClient: RedisClient) {

    private val log: Logger = LoggerFactory.getLogger("no.nav.syfo.infrastructure.client.cache")
    val mapper = configuredJacksonMapper()

    inline fun <reified T> getObject(key: String): T? {
        val value = get(key)
        return if (value != null) mapper.readValue(value, T::class.java) else null
    }

    inline fun <reified T> getListObject(key: String): List<T>? {
        val value = get(key)
        return if (value != null) {
            mapper.readValue(value, mapper.typeFactory.constructCollectionType(ArrayList::class.java, T::class.java))
        } else null
    }

    inline fun <reified T> getSetObject(key: String): Set<T>? {
        val value = get(key)
        return if (value != null) {
            mapper.readValue(value, mapper.typeFactory.constructCollectionType(HashSet::class.java, T::class.java))
        } else null
    }

    fun get(key: String): String? {
        try {
            return redisClient.get(key)
        } catch (e: JedisConnectionException) {
            log.warn("Got connection error when fetching from valkey! Continuing without cached value", e)
            return null
        }
    }

    fun <T> setObject(key: String, value: T, expireSeconds: Long) {
        set(key, mapper.writeValueAsString(value), expireSeconds)
    }

    fun set(key: String, value: String, expireSeconds: Long) {
        try {
            redisClient.set(
                key,
                value,
                SetParams().ex(expireSeconds),
            )
        } catch (e: JedisConnectionException) {
            log.warn("Got connection error when storing in valkey! Continue without caching", e)
        }
    }
}
