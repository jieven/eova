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
     * user 属性白名单配置项 / 默认值
     */
    private static final String CONF_USER_ATTR = "eova.sec.user.attr";
    private static final String DEFAULT_USER_ATTR = "id,name,rid,role.lv,companyId,orgId";

    /**
     * 表达式允许使用的指令白名单（仅这些语法可出现在动态表达式中）
     * #(user.*) 为输出表达式，单独校验，不放入指令名集合
     */
    private static final HashSet<String> ALLOWED_SYNTAX = new HashSet<>();

    static {
        ALLOWED_SYNTAX.add("#if");
        ALLOWED_SYNTAX.add("#else");
        ALLOWED_SYNTAX.add("#end");
    }

    /**
     * #指令 或 #( 输出
     */
    private static final Pattern DIR_TOKEN = Pattern.compile("#([a-zA-Z_][\\w]*)|#(\\()");

    /**
     * user 属性访问：user.id / user.role.lv / user.company_id??0
     */
    private static final Pattern USER_ATTR = Pattern.compile("\\buser\\.([a-zA-Z_][\\w]*(?:\\.[a-zA-Z_][\\w]*)*)");

    /**
     * 任意方法调用：user.execute( / include(
     */
    private static final Pattern METHOD_CALL = Pattern.compile("\\b[a-zA-Z_][\\w]*\\s*\\(");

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
     * 2. 仅允许白名单语法：#(user.*) / #if / #else / #end
     * 3. #(user.xxx) 属性须在配置 eova.sec.user.attr 白名单内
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
        // 2. Enjoy 语法白名单
        checkSyntaxWhitelist(exp);
        // 3. user 属性白名单
        checkUserAttrWhitelist(exp);

        return render(exp, kv);
    }

    /**
     * 动态文本解析（filter / view / defaulter 等，不以 select 开头）
     * 仅允许白名单语法 + user 属性白名单
     */
    public static String parseTxt(String exp, Kv kv) {
        if (x.isEmpty(exp)) {
            return exp;
        }

        exp = normalize(exp);
        checkSyntaxWhitelist(exp);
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
     * Enjoy 语法白名单：仅 #(user.*) / #if / #else / #end
     * 拦截 #include #set #for 等危险指令
     */
    private static void checkSyntaxWhitelist(String exp) {
        Matcher m = DIR_TOKEN.matcher(exp);
        while (m.find()) {
            // #(...) 输出表达式
            if (m.group(2) != null) {
                int open = m.end() - 1; // '(' 位置
                String body = extractBalanced(exp, open);
                checkOutputExpr(body);
                continue;
            }

            String dir = "#" + m.group(1);
            if (!ALLOWED_SYNTAX.contains(dir)) {
                x.log.error("非法表达式指令" + exp);
                throw new RuntimeException("非法表达式指令");
            }

            // #if(...) 条件内禁止方法调用 / 静态调用
            if ("#if".equals(dir)) {
                int i = m.end();
                while (i < exp.length() && Character.isWhitespace(exp.charAt(i))) {
                    i++;
                }
                if (i >= exp.length() || exp.charAt(i) != '(') {
                    throw new RuntimeException("非法表达式,#if后必须跟条件");
                }
                checkConditionExpr(extractBalanced(exp, i));
            }
        }
    }

    /**
     * #(...) 仅允许 user 属性输出，如 #(user.id) / #(user.company_id??0)
     */
    private static void checkOutputExpr(String expr) {
        expr = expr.trim();
        if (!expr.startsWith("user.")) {
            throw new RuntimeException("非法表达式,#()仅允许user属性");
        }
        if (expr.indexOf('@') >= 0 || METHOD_CALL.matcher(expr).find()) {
            throw new RuntimeException("非法表达式,禁止方法调用");
        }
        // user.a.b / user.a.b??default
        if (!expr.matches("user(\\.[a-zA-Z_][\\w]*)+(\\?\\?.+)?")) {
            throw new RuntimeException("非法表达式,#()仅允许user属性");
        }
    }

    /**
     * #if(...) 条件：禁止 @静态调用与方法调用
     */
    private static void checkConditionExpr(String expr) {
        if (expr.indexOf('@') >= 0 || METHOD_CALL.matcher(expr).find()) {
            throw new RuntimeException("非法表达式,#if条件禁止方法调用");
        }
    }

    /**
     * 从 openIdx 的 '(' 起截取配对括号内内容
     */
    private static String extractBalanced(String s, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return s.substring(openIdx + 1, i);
                }
            }
        }
        throw new RuntimeException("非法表达式,括号不匹配");
    }

    /**
     * 校验模板中 user 可访问属性是否在白名单内
     * 配置：eova.sec.user.attr = id,rid,role.lv,company_id,name
     */
    private static void checkUserAttrWhitelist(String exp) {
        String conf = x.conf.get(CONF_USER_ATTR, DEFAULT_USER_ATTR);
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
