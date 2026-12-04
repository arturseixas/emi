# Chave de assinatura

Coloque aqui `emi-release.jks` e `keystore.properties` (entregues à parte, fora do git):

```
storeFile=emi-release.jks
storePassword=...
keyAlias=emi
keyPassword=...
```

Sem esses arquivos o `assembleRelease` gera um APK não assinado.
