/**
 * Copyright (c) 2015-2026 EOVA.CN. All rights reserved.
 * Licensed under the LGPL-3.0 license
 * For authorization, please contact: admin@eova.cn
 */
package cn.eova.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import cn.eova.tools.EovaTool;
import cn.eova.tools.x;
import com.jfinal.kit.Kv;
import com.jfinal.template.Engine;

/**
 * 动态表达式解析器
 * 变量+逻辑运算
 * @author Jieven
 *
 */
public class ExpUtil {

    /**
     * user 属性访问：user.id / user.role.lv / user.company_id??0
     */
    private static final Pattern USER_ATTR = Pattern.compile("\\buser\\.([a-zA-Z_][\\w]*(?:\\.[a-zA-Z_][\\w]*)*)");

    /**
     * user 方法调用：user.execute( / user.getId(
     */
    private static final Pattern USER_METHOD = Pattern.compile("\\buser\\.[a-zA-Z_][\\w]*\\s*\\(");

    /**
     * 字符串模版解析
     * @param template 字符串模版
     * @param pms 对象参数
     * @return
     */
    public static String parse(String template, Map<String, String> pms) {
        if (x.isEmpty(template) || pms == null) {
            return template;
        }

        return Engine.use().getTemplateByString(template, true).renderToString(pms);
    }

    /**
     * 动态查询SQL解析
     * <pre>
     * 安全约束：
     * 1. 必须以 select 开头
     * 2. #(user.xxx) 属性须在配置 eova.sec.user.attr 白名单内
     * </pre>
     * @param exp
     * @param kv
     * @return
     */
    public static String parseSelect(String exp, Kv kv) {
        if (x.isEmpty(exp)) {
            return exp;
        }

        exp = normalize(exp);

        // 1. 必须是 select 开头
        checkSelect(exp);
        // 2. user 属性白名单
        checkUserAttrWhitelist(exp);

        return render(exp, kv);
    }

    /**
     * 动态文本解析（filter / view / defaulter 等，不以 select 开头）
     * 仅做 user 属性白名单校验
     */
    public static String parseTxt(String exp, Kv kv) {
        if (x.isEmpty(exp)) {
            return exp;
        }

        exp = normalize(exp);
        checkUserAttrWhitelist(exp);

        return render(exp, kv);
    }

    private static String render(String template, Kv kv) {
        if (kv == null) {
            return template;
        }
        return Engine.use().getTemplateByString(template, true).renderToString(kv);
    }

    private static String normalize(String exp) {
        exp = exp.replace("\n\t", "");
        exp = exp.replace("\r", "");
        exp = exp.replace("\t", " ");
        return exp;
    }

    /**
     * SQL 必须以 "select " 开头（select + 空格）
     */
    private static void checkSelect(String exp) {
        String s = exp.trim().toLowerCase();
        if (!s.regionMatches(true, 0, "select ", 0, 7)) {
            throw new RuntimeException("非法SQL查询表达式");
        }
    }

    /**
     * 校验模板中 user 可访问属性是否在白名单内
     * 配置：eova.sec.user.attr = id,rid,role.lv,company_id,name
     */
    private static void checkUserAttrWhitelist(String exp) {
        if (USER_METHOD.matcher(exp).find()) {
            throw new RuntimeException("非法表达式,禁止调用user方法");
        }

        String conf = x.conf.get("eova.sec.user.attr", "id,name,rid,role.lv,company_id,org_id");
        Set<String> allow = new HashSet<>();
        if (!x.isEmpty(conf)) {
            for (String a : conf.split(",")) {
                String attr = a.trim();
                if (!attr.isEmpty()) {
                    allow.add(attr);
                }
            }
        }

        Matcher m = USER_ATTR.matcher(exp);
        while (m.find()) {
            String path = m.group(1);
            if (!allow.contains(path)) {
                throw new RuntimeException("非法表达式,user属性不在白名单: " + path);
            }
        }
    }

    /**
     * 字符串模版解析
     * @param path 模版文件路径
     * @param kv 对象参数
     * @return
     */
    public static String parseTemplate(String path, Kv kv) {
        if (x.isEmpty(path) || kv == null) {
            return path;
        }

        return Engine.use().getTemplate(path).renderToString(kv);
    }

    /**
     * 解析EovaOption 表达式与参数
     * 支持软解析
     * <pre>
     * 案例1 = 单参
     * SQL = "select_xxx1 : select * from xxx where id = ?"
     * EXP = "selectEovaUser;10";
     * 案例1 in 多参
     * SQL = "select_xxx2 : select * from xxx where id in (?, ?)"
     * EXP = "selectEovaUser;10,20,30";
     * </pre>
     */
    public static List<Object> buildExpPara(String[] pms) {
        List<Object> list = new ArrayList<>();

        for (String pm : pms) {
            list.add(pm.trim());
        }

        return list;
    }

    /**
     * 解析预配置表达式和参数
     * 支持 硬解析+软解析 并存
     * <pre>
     * 案例:
     * SQL = "select * from table where uid in %s"
     * EXP = "selectEovaUser;@(1,2,3);10000";
     * </pre>
     */
    public static List<Object> buildSqlPara(String exp) {
        List<Object> paras = new ArrayList<>();

        try {
            // 如果有;号, 说明要进行软硬解析, 优先
            String FG = exp.indexOf(";") == -1 ? "," : ";";
            String[] strs = exp.split(FG);

            // 第一位参数是SQL表达式Key
            //exp = EovaConfig.getExp(strs[0]);
//            if (exp == null) {
//                System.err.println(String.format("无法获取到表达式,请检查表达式配置,表达式Key=%s,添加新的表达式后重启服务才能生效!", strs[0]));
//                throw new RuntimeException();
//            }

            // 硬解析参数 -> 主要解决 in (1,2,3)
            ArrayList<Object> formatParm = new ArrayList<>();
            // 存在硬编码参数(必须)
            if (exp.indexOf("%s") != -1) {
                for (int i = 1; i < strs.length; i++) {
                    String str = strs[i].trim();
                    if (str.startsWith("@")) {
                        formatParm.add(x.str.delStart(str, "@"));
                    }
                }
                // 代入硬编码参数
                exp = String.format(exp, EovaTool.toArray(formatParm));
            }

            // 软解析
            for (int i = 1; i < strs.length; i++) {
                if (strs[i].startsWith("@")) {
                    continue;
                }
                paras.add(getSqlParam(strs[i]));
            }
        } catch (Exception e) {
            throw new RuntimeException("预处理自定义查找框表达式异常，Exp=" + exp);
        }

        return paras;
    }

    /**
     * 获取SQL参数，优先Integer，不能转就当String
     *
     * @param str
     * @return
     */
    public static Object getSqlParam(String str) {
        try {
            return Integer.parseInt(str);
        } catch (Exception e) {
            return str;
        }
    }

}
