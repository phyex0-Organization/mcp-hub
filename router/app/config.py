from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    mongo_uri: str = "mongodb://mcp_hub:changeme@localhost:27017/mcp_hub?authSource=admin"
    mongo_db: str = "mcp_hub"
    bootstrap_config: str = "/app/config/bootstrap.yaml"
    bootstrap_admin_user: str = "admin"
    bootstrap_admin_password: str = "admin123"
    master_encryption_key: str = ""
    jwt_secret: str = "dev-jwt-secret-change-me"
    jwt_expire_hours: int = 24
    mcp_public_url: str = "http://localhost:8080/mcp"
    fileserver_root: str = "/data/fileserver"
    indexer_worker_url: str = "http://indexer-worker:8003"


settings = Settings()
