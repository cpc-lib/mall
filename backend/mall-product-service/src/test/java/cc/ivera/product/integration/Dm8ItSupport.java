package cc.ivera.product.integration;

import cc.ivera.product.infrastructure.persistence.mapper.ProductMapper;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * DM8 数据库集成测试基类。
 *
 * <p>仅由 `mvn verify -Pdb-it` 触发，默认 `mvn test` 不加载。要求：
 * <ul>
 *   <li>`MALL_IT_DB_URL` 必须指向独立 schema，禁止 SYSDBA；</li>
 *   <li>`MALL_IT_DB_PASSWORD` 必须显式提供（不落库、不硬编码）；</li>
 *   <li>schema 已由 `backend/scripts/init-it-db.ps1` 初始化。</li>
 * </ul>
 */
abstract class Dm8ItSupport {

    protected static HikariDataSource dataSource;
    protected static JdbcTemplate jdbc;
    protected static ProductMapper productMapper;
    protected static TransactionTemplate transactionTemplate;
    protected static String schema;

    @BeforeAll
    static void connect() throws Exception {
        String url = setting("MALL_IT_DB_URL", "jdbc:dm://127.0.0.1:5236?schema=MALL_IT");
        String user = setting("MALL_IT_DB_USER", "SYSDBA");
        String password = setting("MALL_IT_DB_PASSWORD", null);

        assumeTrue(password != null && !password.isBlank(),
            "未设置 MALL_IT_DB_PASSWORD，跳过 DM8 集成测试");
        schema = schemaOf(url);
        assumeTrue(!"SYSDBA".equalsIgnoreCase(schema),
            "MALL_IT_DB_URL 必须指向独立 schema（不能是 SYSDBA），当前: " + url);

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5_000);
        config.setPoolName("mall-it");
        dataSource = new HikariDataSource(config);
        jdbc = new JdbcTemplate(dataSource);

        Integer tables = jdbc.queryForObject(
            "SELECT COUNT(*) FROM ALL_TABLES WHERE OWNER = ? AND TABLE_NAME IN ('T_PRODUCT','T_INVENTORY_TRANSACTION')",
            Integer.class, schema.toUpperCase(Locale.ROOT));
        assumeTrue(tables != null && tables == 2,
            "schema " + schema + " 未初始化，请先执行 backend/scripts/init-it-db.ps1");

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
            .getResources("classpath*:mapper/ProductMapper.xml"));
        SqlSessionFactory factory = factoryBean.getObject();
        productMapper = new SqlSessionTemplate(factory).getMapper(ProductMapper.class);
        transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @AfterAll
    static void close() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    private static String setting(String key, String defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            value = System.getenv(key);
        }
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static String schemaOf(String url) {
        Matcher matcher = Pattern.compile("[?&]schema=([^&]+)", Pattern.CASE_INSENSITIVE).matcher(url);
        if (!matcher.find()) {
            throw new IllegalStateException("MALL_IT_DB_URL 必须包含 schema 参数: " + url);
        }
        return matcher.group(1);
    }
}
