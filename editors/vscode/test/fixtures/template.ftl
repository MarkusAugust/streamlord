<#-- Hver linje med kommentar skal gi markeringen kommentaren beskriver. <div data-text=""> her er kommentar. -->
<#import "/lib.ftl" as lib>
<#assign open = true>
<div data-signals="{count: ${count}}">                                <#-- GUL: malen skriver en verdi inn i et uttrykk -->
  <#if open>
  <span data-text="$count"></span>                                   <#-- ingen markering -->
  <#else>
  <span data-show="!$open"></span>                                   <#-- ingen markering -->
  </#if>
  <#list orders as order>
  <li data-on:click="@post('/orders/${order.id}')">${order.name}</li>       <#-- GUL: malen skriver en verdi inn i et uttrykk -->
  </#list>
  <@lib.knapp data-on:click="x()" />                                 <#-- ingen markering (makrokall er ikke et element) -->
  [#if x]<i data-text="[=count]"></i>[/#if]                          <#-- GUL: malen skriver en verdi inn i et uttrykk, i klammesyntaks -->
  <span data-text="`Hei ${order.name!'ukjent'}`"></span>              <#-- GUL: FreeMarker skriver ${} inn i uttrykket før nettleseren leser det, også i en JavaScript-malstreng -->
  <div data-signal:foo="1"></div>                                    <#-- GUL: did you mean data-signals -->
  <div data-on="x()"></div>                                          <#-- RØD: data-on trenger nøkkel -->
</div>
