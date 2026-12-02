package com.smartspend.servlet;

import com.smartspend.util.DB;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;

@WebServlet("/api/*")
public class ApiServlet extends HttpServlet {
    private void json(HttpServletResponse r, String body) throws IOException {
        r.setContentType("application/json"); r.setCharacterEncoding("UTF-8"); r.getWriter().write(body);
    }
    private String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
    private String val(HttpServletRequest q, String k, String d) {
        String v=q.getParameter(k); return v==null?d:v.trim();
    }
    private BigDecimal money(HttpServletRequest q, String k) {
        BigDecimal n=new BigDecimal(q.getParameter(k));
        if(n.signum()<=0) throw new IllegalArgumentException("Amount must be greater than zero.");
        return n;
    }
    private int id(HttpServletRequest q) { return Integer.parseInt(q.getParameter("id")); }

    @Override protected void doGet(HttpServletRequest req,HttpServletResponse res)throws IOException {
        String path=req.getPathInfo();
        try(Connection c=DB.getConnection()) {
            if("/transactions".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("SELECT * FROM transactions ORDER BY transaction_date DESC,id DESC");
                    ResultSet rs=p.executeQuery()) {
                    StringBuilder b=new StringBuilder("["); boolean first=true;
                    while(rs.next()){if(!first)b.append(",");first=false;
                        b.append("{\"id\":").append(rs.getInt("id")).append(",\"type\":\"").append(rs.getString("type"))
                         .append("\",\"amount\":").append(rs.getBigDecimal("amount")).append(",\"category\":\"").append(esc(rs.getString("category")))
                         .append("\",\"paymentMode\":\"").append(esc(rs.getString("payment_mode"))).append("\",\"description\":\"")
                         .append(esc(rs.getString("description"))).append("\",\"date\":\"").append(rs.getDate("transaction_date")).append("\"}");}
                    json(res,b.append("]").toString());
                }
            } else if("/budgets".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("SELECT b.*,COALESCE(SUM(t.amount),0) spent FROM budgets b LEFT JOIN transactions t ON t.category=b.category AND t.type='EXPENSE' AND DATE_FORMAT(t.transaction_date,'%Y-%m')=b.month_key WHERE b.month_key=? GROUP BY b.id ORDER BY b.category")) {
                    p.setString(1,val(req,"month",LocalDate.now().toString().substring(0,7)));
                    ResultSet rs=p.executeQuery(); StringBuilder b=new StringBuilder("[");boolean f=true;
                    while(rs.next()){if(!f)b.append(",");f=false;b.append("{\"id\":").append(rs.getInt("id")).append(",\"category\":\"").append(esc(rs.getString("category"))).append("\",\"limit\":").append(rs.getBigDecimal("limit_amount")).append(",\"spent\":").append(rs.getBigDecimal("spent")).append("}");}
                    json(res,b.append("]").toString());
                }
            } else if("/goals".equals(path)) {
                try(Statement s=c.createStatement();ResultSet rs=s.executeQuery("SELECT * FROM savings_goals ORDER BY id DESC")) {
                    StringBuilder b=new StringBuilder("[");boolean f=true;
                    while(rs.next()){if(!f)b.append(",");f=false;b.append("{\"id\":").append(rs.getInt("id")).append(",\"name\":\"").append(esc(rs.getString("goal_name"))).append("\",\"target\":").append(rs.getBigDecimal("target_amount")).append(",\"saved\":").append(rs.getBigDecimal("saved_amount")).append(",\"date\":\"").append(rs.getDate("target_date")==null?"":rs.getDate("target_date")).append("\"}");}
                    json(res,b.append("]").toString());
                }
            } else if("/summary".equals(path)) {
                String month=val(req,"month",LocalDate.now().toString().substring(0,7));
                try(PreparedStatement p=c.prepareStatement("SELECT type,COALESCE(SUM(amount),0) total FROM transactions WHERE DATE_FORMAT(transaction_date,'%Y-%m')=? GROUP BY type")) {
                    p.setString(1,month);ResultSet rs=p.executeQuery();BigDecimal income=BigDecimal.ZERO,expense=BigDecimal.ZERO;
                    while(rs.next()){if("INCOME".equals(rs.getString("type")))income=rs.getBigDecimal("total");else expense=rs.getBigDecimal("total");}
                    json(res,"{\"income\":"+income+",\"expense\":"+expense+",\"balance\":"+income.subtract(expense)+"}");
                }
            } else {res.sendError(404);}
        } catch(Exception e){res.setStatus(500);json(res,"{\"error\":\""+esc(e.getMessage())+"\"}");}
    }

    @Override protected void doPost(HttpServletRequest req,HttpServletResponse res)throws IOException {
        String path=req.getPathInfo();
        try(Connection c=DB.getConnection()) {
            if("/transactions".equals(path)) {
                String type=val(req,"type","").toUpperCase();
                if(!type.equals("INCOME")&&!type.equals("EXPENSE"))throw new IllegalArgumentException("Choose income or expense.");
                try(PreparedStatement p=c.prepareStatement("INSERT INTO transactions(type,amount,category,payment_mode,description,transaction_date) VALUES(?,?,?,?,?,?)")) {
                    p.setString(1,type);p.setBigDecimal(2,money(req,"amount"));p.setString(3,val(req,"category","Other"));
                    p.setString(4,val(req,"paymentMode","Cash"));p.setString(5,val(req,"description",""));
                    p.setDate(6,Date.valueOf(val(req,"date",LocalDate.now().toString())));p.executeUpdate();
                }
            } else if("/budgets".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("INSERT INTO budgets(category,month_key,limit_amount) VALUES(?,?,?) ON DUPLICATE KEY UPDATE limit_amount=VALUES(limit_amount)")) {
                    p.setString(1,val(req,"category","Other"));p.setString(2,val(req,"month",LocalDate.now().toString().substring(0,7)));p.setBigDecimal(3,money(req,"limit"));p.executeUpdate();
                }
            } else if("/goals".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("INSERT INTO savings_goals(goal_name,target_amount,saved_amount,target_date) VALUES(?,?,?,?)")) {
                    p.setString(1,val(req,"name","Savings goal"));p.setBigDecimal(2,money(req,"target"));p.setBigDecimal(3,new BigDecimal(val(req,"saved","0")));
                    String d=val(req,"date","");if(d.isBlank())p.setNull(4,Types.DATE);else p.setDate(4,Date.valueOf(d));p.executeUpdate();
                }
            } else {res.sendError(404);return;}
            json(res,"{\"success\":true}");
        } catch(Exception e){res.setStatus(400);json(res,"{\"error\":\""+esc(e.getMessage())+"\"}");}
    }

    @Override protected void doPut(HttpServletRequest req,HttpServletResponse res)throws IOException {
        String path=req.getPathInfo();
        try(Connection c=DB.getConnection()) {
            if("/transactions".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("UPDATE transactions SET type=?,amount=?,category=?,payment_mode=?,description=?,transaction_date=? WHERE id=?")) {
                    p.setString(1,val(req,"type","EXPENSE").toUpperCase());p.setBigDecimal(2,money(req,"amount"));p.setString(3,val(req,"category","Other"));
                    p.setString(4,val(req,"paymentMode","Cash"));p.setString(5,val(req,"description",""));p.setDate(6,Date.valueOf(val(req,"date",LocalDate.now().toString())));p.setInt(7,id(req));p.executeUpdate();
                }
            } else if("/goals".equals(path)) {
                try(PreparedStatement p=c.prepareStatement("UPDATE savings_goals SET saved_amount=? WHERE id=?")) {p.setBigDecimal(1,new BigDecimal(req.getParameter("saved")));p.setInt(2,id(req));p.executeUpdate();}
            } else {res.sendError(404);return;}
            json(res,"{\"success\":true}");
        } catch(Exception e){res.setStatus(400);json(res,"{\"error\":\""+esc(e.getMessage())+"\"}");}
    }

    @Override protected void doDelete(HttpServletRequest req,HttpServletResponse res)throws IOException {
        String path=req.getPathInfo();
        String table="/transactions".equals(path)?"transactions":"/budgets".equals(path)?"budgets":"/goals".equals(path)?"savings_goals":null;
        if(table==null){res.sendError(404);return;}
        try(Connection c=DB.getConnection();PreparedStatement p=c.prepareStatement("DELETE FROM "+table+" WHERE id=?")) {
            p.setInt(1,id(req));p.executeUpdate();json(res,"{\"success\":true}");
        } catch(Exception e){res.setStatus(400);json(res,"{\"error\":\""+esc(e.getMessage())+"\"}");}
    }
}
