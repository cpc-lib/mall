package cc.ivera.order.infrastructure.persistence;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MyBatis XML 与 DM8 方言冒烟测试：
 * 1) 使用 MyBatis XMLMapperBuilder 真正解析全部 mapper/*.xml，确保命名空间、resultType、refid、SQL 片段无语法与映射错误；
 * 2) 校验不含 MySQL 专有函数（DATE_FORMAT / IFNULL / ON DUPLICATE KEY UPDATE），保障 DM8 兼容性。
 */
class OrderMapperXmlSmokeTest {

    private static final List<String> FORBIDDEN_MYSQL_PATTERNS = List.of(
        "DATE_FORMAT(",
        "IFNULL(",
        "ON DUPLICATE KEY UPDATE"
    );

    @Test
    void allOrderMapperXmlsParseCleanlyAndComplyWithDm8Dialect() throws Exception {
        Path mapperDir = Path.of("src/main/resources/mapper");
        assertTrue(Files.isDirectory(mapperDir), "mapper 目录应存在");

        Configuration configuration = new Configuration();
        List<Path> xmlFiles;
        try (Stream<Path> s = Files.list(mapperDir)) {
            xmlFiles = s.filter(p -> p.toString().endsWith(".xml")).toList();
        }
        assertFalse(xmlFiles.isEmpty(), "至少应存在一个 MyBatis Mapper XML");

        for (Path xml : xmlFiles) {
            String content = Files.readString(xml, StandardCharsets.UTF_8);
            String upper = content.toUpperCase();
            for (String forbidden : FORBIDDEN_MYSQL_PATTERNS) {
                assertFalse(upper.contains(forbidden),
                    () -> xml.getFileName() + " 包含非 DM8 兼容语法: " + forbidden);
            }
            try (InputStream in = Files.newInputStream(xml)) {
                XMLMapperBuilder builder = new XMLMapperBuilder(
                    in, configuration, xml.toAbsolutePath().toString(), configuration.getSqlFragments());
                builder.parse();
            }
        }

        assertTrue(configuration.hasStatement(
            "cc.ivera.order.infrastructure.persistence.mapper.SalesDailyStatMapper.mergeDailySalesStat"));
        assertTrue(configuration.hasStatement(
            "cc.ivera.order.infrastructure.persistence.mapper.SalesDailyStatMapper.mergeDailyProductSalesStat"));
        assertTrue(configuration.hasStatement(
            "cc.ivera.order.infrastructure.persistence.mapper.SeckillMapper.addActivityStock"));
        assertTrue(configuration.hasStatement(
            "cc.ivera.order.infrastructure.persistence.mapper.CouponMapper.insertTemplate"));
    }
}
