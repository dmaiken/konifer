package io.konifer.infrastructure.property

object ConfigurationPropertyKeys {
    const val API = "api"
    const val DATASTORE = "data-store"
    const val OBJECT_STORE = "object-store"
    const val PATH_CONFIGURATION = "paths"
    const val SOURCE = "source"
    const val VARIANT_GENERATION = "variant-generation"
    const val URL_SIGNING = "url-signing"
    const val HTTP = "http"
    const val VARIANT_PROFILES = "variant-profiles"
    const val RULE_DEFINITIONS = "rule-definitions"

    object ApiPropertyKeys {
        const val RULE_EVALUATION = "rule-evaluation"

        object RuleEvaluationPropertyKeys {
            const val PROVIDERS = "providers"
            const val ENABLED = "enabled"
        }
    }

    object DataStorePropertyKeys {
        const val PROVIDER = "provider"
        const val POSTGRES = "postgresql"

        object PostgresPropertyKeys {
            const val DATABASE = "database"
            const val HOST = "host"
            const val PASSWORD = "password"
            const val PORT = "port"
            const val USER = "user"
            const val SSL_MODE = "ssl-mode"
            const val SSL_ROOT_CERT = "ssl-root-cert"
        }
    }

    object ObjectRepositoryPropertyKeys {
        const val PROVIDER = "provider"
        const val S3 = "s3"
        const val FILESYSTEM = "filesystem"

        object S3PropertyKeys {
            const val ACCESS_KEY = "access-key"
            const val ENDPOINT_URL = "endpoint-url"
            const val REGION = "region"
            const val SECRET_KEY = "secret-key"
            const val FORCE_PATH_STYLE = "force-path-style"
        }

        object FileSystemPropertyKeys {
            const val MOUNT_PATH = "mount-path"
        }
    }

    object SourceConfigurationPropertyKeys {
        const val URL = "url"
        const val MULTIPART = "multipart"

        object UrlConfigurationPropertyKeys {
            const val ALLOWED_DOMAINS = "allowed-domains"
            const val MAX_BYTES = "max-bytes"
        }

        object MultipartConfigurationPropertyKeys {
            const val MAX_BYTES = "max-bytes"
        }
    }

    object VariantGenerationConfigurationPropertyKeys {
        const val QUEUE_SIZE = "queue-size"
        const val SYNCHRONOUS_PRIORITY = "synchronous-priority"
        const val WORKERS = "workers"
    }

    object UrlSigningConfigurationPropertyKeys {
        const val ENABLED = "enabled"
        const val ALGORITHM = "algorithm"
        const val SECRET_KEY = "secret-key"
    }

    object HttpPropertyKeys {
        const val PUBLIC_URL = "public-url"
    }

    object RuleDefinitionPropertyKeys {
        const val PROVIDER = "provider"
        const val MODEL = "model"
        const val PROMPTS = "prompts"
        const val THRESHOLD = "threshold"
    }

    object PathPropertyKeys {
        const val LQIP = "lqip"
        const val LIMITS = "limits"
        const val ALLOWED_FORMATS = "allowed-formats"
        const val OBJECT_STORE = "object-store"
        const val DELIVERY = "delivery"
        const val TRANSFORM = "transform"
        const val CACHE_CONTROL = "cache-control"
        const val UPLOAD_RULESET = "upload-ruleset"

        object AssetLimitPropertyKeys {
            const val MAX_WIDTH = "max-width"
            const val MAX_HEIGHT = "max-height"
            const val MAX_PIXELS = "max-pixels"
            const val MAX_PAGES = "max-pages"
            const val MAX_PIXELS_PER_PAGE = "max-pixels-per-page"
        }

        object TransformPropertyKeys {
            const val PREPROCESSING = "preprocessing"
            const val EAGER_VARIANTS = "eager-variants"
            const val ON_DEMAND_VARIANT = "on-demand-variant"
            const val EXPIRE = "expire"
            const val LIMITS = "limits"

            const val RETENTION = "retention"

            object RetentionPropertyKeys {
                const val EXPIRE = "expire"
                const val CACHE = "cache"

                object CachePropertyKeys {
                    const val MAX_VARIANTS = "max-variants"
                    const val ACCESS_SCORE_HALF_LIFE = "access-score-half-life"
                }
            }

            object PreProcessingPropertyKeys {
                const val ENABLED = "enabled"
                const val CLAMP_HEIGHT = "clamp-height"
                const val CLAMP_WIDTH = "clamp-width"
            }

            object OnDemandVariantsPropertyKeys {
                const val MODE = "mode"
            }

            object ExpirePropertyKeys {
                const val STRATEGY = "strategy"
                const val TTL = "ttl"
            }

            object LimitsPropertyKeys {
                const val MAX_WIDTH = "max-width"
                const val MAX_HEIGHT = "max-height"
                const val MAX_PIXELS = "max-pixels"
            }
        }

        object ObjectStorePropertyKeys {
            const val BUCKET = "bucket"
        }

        object DeliveryPropertyKeys {
            const val STRATEGY = "strategy"
            const val PRESIGNED = "presigned"
            const val TEMPLATE = "template"

            object PreSignedPropertyKeys {
                const val TTL = "ttl"
            }

            object TemplatePropertyKeys {
                const val STRING = "string"
            }
        }

        object CacheControlPropertyKeys {
            const val ENABLED = "enabled"
            const val MAX_AGE = "max-age"
            const val SHARED_MAX_AGE = "s-maxage"
            const val VISIBILITY = "visibility"
            const val REVALIDATE = "revalidate"
            const val STALE_WHILE_REVALIDATE = "stale-while-revalidate"
            const val STALE_IF_ERROR = "stale-if-error"
            const val IMMUTABLE = "immutable"
        }

        object UploadRulesetPropertyKeys {
            const val DEFAULT = "default"
            const val ACCEPT_RULES = "accept-rules"
            const val REJECT_RULES = "reject-rules"
            const val MODIFY_RULES = "modify-rules"

            object RulePropertyKeys {
                const val RULE = "rule"
                const val VIOLATION_RESPONSE = "violation-response"
                const val LABELS = "labels"
            }
        }
    }
}
