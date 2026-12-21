@import no.fristil.Tilstand
@param Tilstand tilstand
<!-- Hver linje med kommentar skal gi markeringen kommentaren beskriver. -->
<div data-signals="{count: ${tilstand.count}}">                      <!-- GUL: malen skriver en verdi inn i et uttrykk -->
  <span data-text="${tilstand.navn}"></span>                         <!-- GUL: malen skriver en verdi inn i et uttrykk -->
  <span data-text="!{tilstand.raw}"></span>                          <!-- GUL: malen skriver en uescapet verdi inn i et uttrykk -->
  @if(tilstand.open)
  <p data-show="$open" class="@if(tilstand.x)a@endif">x</p>          <!-- ingen markering -->
  @endif
  @for(var order : tilstand.orders)
  <li data-on:click__debunce.500ms="@post('/x')">${order}</li>          <!-- RØD: ukjent modifier -->
  @endfor
  <div data-on:click="@if(a) x() @endif"></div>                      <!-- ingen markering (JTE-kontrollflyt i verdien) -->
  <div data-text="$count +"></div>                                   <!-- RØD: syntaksfeil -->
  <%-- <div data-text=""> i en JTE-kommentar --%>
</div>
