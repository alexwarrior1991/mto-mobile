# Lo que R8 no ve por sí solo. Retrofit, OkHttp, kotlinx.serialization, Room y Hilt traen sus propias reglas.

# Los mensajes "lite" de protobuf (el contrato de mto-field) leen sus campos por reflexión.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# gRPC elige su transporte y su resolución de nombres por nombre de clase.
-keep class io.grpc.okhttp.OkHttpChannelProvider
-keep class io.grpc.internal.DnsNameResolverProvider
-keep class io.grpc.internal.PickFirstLoadBalancerProvider
-dontwarn io.grpc.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.google.j2objc.annotations.**
